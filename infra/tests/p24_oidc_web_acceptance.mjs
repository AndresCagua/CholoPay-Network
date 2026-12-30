import assert from "node:assert/strict";
import { createPublicKey, verify } from "node:crypto";
import { createServer } from "node:http";
import { chromium } from "playwright";

const origin = required("P24_COSTA_UI_URL");
const issuer = required("P24_TEST_ISSUER").replace(/\/$/, "");
const username = required("P24_TEST_USERNAME");
const password = required("P24_TEST_PASSWORD");
const fixturePort = Number(required("P24_FIXTURE_PORT"));
const fixtureUrl = `http://127.0.0.1:${fixturePort}`;
const accountId = "p24-browser-costa-customer";
let jwks;
let seenAuthenticatedWalletRequest = false;
let fixtureRequests = 0;

function required(name) {
  const value = process.env[name];
  if (!value) throw new Error(`Missing isolated browser setting: ${name}`);
  return value;
}

function decodeSegment(value) {
  return JSON.parse(Buffer.from(value, "base64url").toString("utf8"));
}

async function authorize(authorization) {
  if (typeof authorization !== "string" || !authorization.startsWith("Bearer ")) return false;
  const token = authorization.slice(7);
  const pieces = token.split(".");
  if (pieces.length !== 3) return false;
  try {
    const header = decodeSegment(pieces[0]);
    const claims = decodeSegment(pieces[1]);
    if (header.alg !== "RS256" || typeof header.kid !== "string") return false;
    const key = jwks.keys.find((item) => item.kid === header.kid && item.use === "sig" && item.kty === "RSA");
    if (!key) return false;
    const signature = Buffer.from(pieces[2], "base64url");
    const signed = Buffer.from(`${pieces[0]}.${pieces[1]}`);
    if (!verify("RSA-SHA256", signed, createPublicKey({ key: { kty: key.kty, n: key.n, e: key.e }, format: "jwk" }), signature)) return false;
    const audience = Array.isArray(claims.aud) ? claims.aud : [claims.aud];
    return claims.iss === issuer && audience.includes("bank-api") && claims.token_use === "access" && Number(claims.exp) * 1000 > Date.now();
  } catch {
    return false;
  }
}

function json(response, status, body) {
  response.writeHead(status, { "content-type": "application/json", "cache-control": "no-store" });
  response.end(JSON.stringify(body));
}

const fixture = createServer(async (request, response) => {
  fixtureRequests++;
  if (request.method !== "POST" || request.url !== "/authorize") return json(response, 404, { detail: "Not found" });
  const authorized = await authorize(request.headers.authorization);
  if (!authorized) return json(response, 401, { detail: "Customer access token required" });
  json(response, 200, { accounts: [{ account_id: accountId, currency: "USD", balance_minor: 5400, available_balance_minor: 5400 }] });
});

async function fixtureAuthorization(token) {
  const response = await fetch(`${fixtureUrl}/authorize`, {
    method: "POST",
    headers: { ...(token ? { authorization: `Bearer ${token}` } : {}), "content-type": "application/json" },
    body: "{}",
  });
  return response.status;
}

async function createSyntheticUser() {
  const adminResponse = await fetch(`${issuer.replace(/\/realms\/[^/]+$/, "/realms/master")}/protocol/openid-connect/token`, {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "password", client_id: "admin-cli", username: "p24admin", password: required("P24_TEST_ADMIN_PASSWORD") }),
  });
  assert.equal(adminResponse.status, 200, "isolated Keycloak admin login failed");
  const admin = await adminResponse.json();
  const userResponse = await fetch(issuer.replace(/\/realms\/[^/]+$/, "/admin/realms/cholopay-local/users"), {
    method: "POST",
    headers: { authorization: `Bearer ${admin.access_token}`, "content-type": "application/json" },
    body: JSON.stringify({ username, firstName: "Browser", lastName: "Acceptance", email: `${username}@example.test`, emailVerified: true, enabled: true, credentials: [{ type: "password", value: password, temporary: false }] }),
  });
  assert.equal(userResponse.status, 201, "could not create synthetic browser user");
}

async function main() {
  fixture.listen(fixturePort, "127.0.0.1");
  try {
    jwks = await (await fetch(`${issuer}/protocol/openid-connect/certs`)).json();
    assert.ok(Array.isArray(jwks.keys) && jwks.keys.length > 0, "Keycloak signing keys unavailable");
    await createSyntheticUser();
    assert.equal(await fixtureAuthorization(null), 401, "controlled API fixture accepted an absent token");

    const browser = await chromium.launch({ headless: true });
    try {
      const page = await browser.newPage();
      let idToken;
      page.on("response", async (response) => {
        if (response.url() === `${issuer}/protocol/openid-connect/token` && response.ok()) {
          try { idToken = (await response.json()).id_token; } catch { /* Do not log token response contents. */ }
        }
      });
      await page.route("**/api/v1/wallet/**", async (route) => {
        const request = route.request();
        const authorization = request.headers().authorization;
        const accepted = await authorize(authorization);
        if (!accepted) {
          await route.fulfill({ status: 401, contentType: "application/json", body: JSON.stringify({ detail: "Customer access token required" }) });
          return;
        }
        seenAuthenticatedWalletRequest = true;
        const url = new URL(request.url());
        const path = url.pathname;
        if (path === "/api/v1/wallet/accounts") {
          await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ accounts: [{ account_id: accountId, currency: "USD", balance_minor: 5400, available_balance_minor: 5400 }] }) });
        } else if (path.endsWith("/balance")) {
          await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ account_id: accountId, currency: "USD", balance_minor: 5400, available_balance_minor: 5400 }) });
        } else if (path.endsWith("/movements") || path.endsWith("/transfers")) {
          await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ data: [], next_cursor: null }) });
        } else {
          await route.fulfill({ status: 404, contentType: "application/json", body: JSON.stringify({ detail: "Fixture route not found" }) });
        }
      });

      // The server renders the form before Next.js loads and hydrates its client handler.
      await page.goto(origin, { waitUntil: "networkidle", timeout: 30_000 });
      assert.equal(await page.getByLabel(/token de cliente/i).count(), 0, "customer UI exposes a manual token field");
      await page.getByRole("button", { name: "Iniciar sesión" }).click();
      await page.waitForURL((url) => url.origin === new URL(issuer).origin, { waitUntil: "domcontentloaded", timeout: 15_000 });
      const loginFields = await page.locator("input").evaluateAll((fields) => fields.map((field) => ({ name: field.name, id: field.id, type: field.type })));
      assert.ok(loginFields.some((field) => field.name === "username"), `Keycloak login form missing username input at ${page.url()}; fields=${JSON.stringify(loginFields)}`);
      await page.locator("input[name=\"username\"]").fill(username);
      await page.locator("input[name=\"password\"]").fill(password);
      await page.getByRole("button", { name: "Sign In" }).click();
      const accountPicker = page.getByRole("combobox", { name: "Cuenta de origen" });
      try {
        await accountPicker.waitFor({ state: "visible", timeout: 30_000 });
        await page.waitForFunction((expected) => document.querySelector('select[aria-label="Cuenta de origen"]')?.value === expected, accountId, { timeout: 15_000 });
      } catch {
        const { origin: currentOrigin, pathname } = new URL(page.url());
        throw new Error(`Authenticated account not selected at ${currentOrigin}${pathname}; wallet request observed: ${seenAuthenticatedWalletRequest}`);
      }
      await page.getByRole("button", { name: "Cerrar sesión" }).waitFor({ state: "visible" });
      assert.ok(seenAuthenticatedWalletRequest, "customer UI did not make an authenticated wallet request");
      assert.ok(typeof idToken === "string" && idToken.length > 0, "browser flow did not receive an ID token for fixture rejection check");
      assert.equal(await fixtureAuthorization(idToken), 401, "controlled API fixture accepted an ID token");
      assert.ok(fixtureRequests >= 2, "fixture authorization checks were not exercised");

      await page.getByRole("button", { name: "Cerrar sesión" }).click();
      await page.getByRole("button", { name: "Iniciar sesión" }).waitFor({ state: "visible" });
      assert.equal(await accountPicker.count(), 0, "logout left customer account selector visible");
      assert.equal(await page.getByText(`Cuenta ${accountId}`, { exact: true }).count(), 0, "logout left customer account data visible");
      assert.equal(await page.getByRole("button", { name: "Cerrar sesión" }).count(), 0, "logout left the authenticated action visible");
      console.log("Costa real-browser acceptance passed: Keycloak Authorization Code + PKCE callback, no manual token field, signed access-token wallet request, absent/ID-token rejection, and UI logout clearing. API evidence is a controlled fixture, not a real bank.");
    } finally {
      await browser.close();
    }
  } finally {
    await new Promise((resolve) => fixture.close(resolve));
  }
}

await main();
