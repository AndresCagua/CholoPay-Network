import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { chromium } from "playwright";

const FUNDING_AMOUNT_MINOR = 1_000;
const PAYMENT_AMOUNT_MINOR = 250;
const banks = [
  {
    name: "Costa",
    apiUrl: requiredEnv("COSTA_API_URL"),
    uiUrl: requiredEnv("COSTA_UI_URL"),
    adminToken: requiredEnv("COSTA_ADMIN_TOKEN"),
    customerTokenLabel: "Token sintético del cliente",
  },
  {
    name: "Sierra",
    apiUrl: requiredEnv("SIERRA_API_URL"),
    uiUrl: requiredEnv("SIERRA_UI_URL"),
    adminToken: requiredEnv("SIERRA_ADMIN_TOKEN"),
    customerTokenLabel: "Token sintético de cliente",
  },
  {
    name: "Oriente",
    apiUrl: requiredEnv("ORIENTE_API_URL"),
    uiUrl: requiredEnv("ORIENTE_UI_URL"),
    adminToken: requiredEnv("ORIENTE_ADMIN_TOKEN"),
    customerTokenLabel: "Token sintético del cliente",
  },
];
const fundingToken = requiredEnv("QR_TEST_FUNDING_TOKEN");
const networkApiUrl = requiredEnv("NETWORK_API_URL");
const operatorToken = requiredEnv("OPERATOR_CONSOLE_TOKEN");
const networkFixtures = [
  { name: "Costa", networkId: "00000000-0000-4000-8000-000000000201", networkCode: "P23_QR_BROWSER_COSTA", participantId: "00000000-0000-4000-8000-000000000101", participantCode: "P23_QR_BROWSER_COSTA" },
  { name: "Sierra", networkId: "00000000-0000-4000-8000-000000000202", networkCode: "P23_QR_BROWSER_SIERRA", participantId: "00000000-0000-4000-8000-000000000102", participantCode: "P23_QR_BROWSER_SIERRA" },
  { name: "Oriente", networkId: "00000000-0000-4000-8000-000000000203", networkCode: "P23_QR_BROWSER_ORIENTE", participantId: "00000000-0000-4000-8000-000000000103", participantCode: "P23_QR_BROWSER_ORIENTE" },
];

function requiredEnv(name) {
  const value = process.env[name];
  if (!value) throw new Error(`Missing required test setting: ${name}`);
  return value;
}

async function requestJson(url, { method = "GET", token, idempotencyKey, body } = {}, label) {
  const headers = { Accept: "application/json" };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (idempotencyKey) headers["Idempotency-Key"] = idempotencyKey;
  if (body !== undefined) headers["Content-Type"] = "application/json";

  const response = await fetch(url, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  let payload = null;
  try {
    payload = await response.json();
  } catch {
    // The caller reports only the HTTP code; bodies can contain sensitive fixture data.
  }
  return { response, payload, label };
}

function requireStatus(result, expected, bankName) {
  assert.equal(
    result.response.status,
    expected,
    `${bankName}: ${result.label} returned HTTP ${result.response.status}`,
  );
  assert.ok(result.payload && typeof result.payload === "object", `${bankName}: ${result.label} returned no JSON object`);
  return result.payload;
}

async function ensureNetworkRegistry() {
  const networkResult = await requestJson(`${networkApiUrl}/internal/v1/operator/networks`, { token: operatorToken }, "network registry read");
  const networkPayload = requireStatus(networkResult, 200, "CholoNet");
  assert.ok(Array.isArray(networkPayload.networks), "CholoNet: network list is missing");
  const networksById = new Map(networkPayload.networks.map((network) => [network.network_id, network]));
  for (const fixture of networkFixtures) {
    const existing = networksById.get(fixture.networkId);
    if (existing) {
      assert.equal(existing.code, fixture.networkCode, `${fixture.name}: existing network code differs`);
      assert.equal(existing.kind, "BANKING", `${fixture.name}: existing network kind differs`);
      assert.equal(existing.status, "ACTIVE", `${fixture.name}: existing network is not active`);
      continue;
    }
    const result = await requestJson(`${networkApiUrl}/internal/v1/operator/networks`, {
      method: "POST",
      token: operatorToken,
      body: { network_id: fixture.networkId, code: fixture.networkCode, kind: "BANKING" },
    }, "synthetic network registration");
    const created = requireStatus(result, 201, fixture.name);
    assert.equal(created.network_id, fixture.networkId, `${fixture.name}: registered network identity differs`);
    networksById.set(created.network_id, created);
  }

  const participantResult = await requestJson(`${networkApiUrl}/internal/v1/operator/participants`, { token: operatorToken }, "participant registry read");
  const participantPayload = requireStatus(participantResult, 200, "CholoNet");
  assert.ok(Array.isArray(participantPayload.participants), "CholoNet: participant list is missing");
  const participantsById = new Map(participantPayload.participants.map((participant) => [participant.participant_id, participant]));
  for (const fixture of networkFixtures) {
    const existing = participantsById.get(fixture.participantId);
    if (existing) {
      assert.equal(existing.network_id, fixture.networkId, `${fixture.name}: existing participant network differs`);
      assert.equal(existing.participant_code, fixture.participantCode, `${fixture.name}: existing participant code differs`);
      assert.equal(existing.participant_status, "ACTIVE", `${fixture.name}: existing participant is not active`);
      continue;
    }
    const result = await requestJson(`${networkApiUrl}/internal/v1/operator/participants`, {
      method: "POST",
      token: operatorToken,
      body: { participant_id: fixture.participantId, network_id: fixture.networkId, code: fixture.participantCode },
    }, "synthetic participant registration");
    const created = requireStatus(result, 201, fixture.name);
    assert.equal(created.participant_id, fixture.participantId, `${fixture.name}: registered participant identity differs`);
    assert.equal(created.network_id, fixture.networkId, `${fixture.name}: registered participant network differs`);
  }
}

async function createCustomer(bank, role) {
  const result = await requestJson(
    `${bank.apiUrl}/v1/customers`,
    {
      method: "POST",
      token: bank.adminToken,
      body: { synthetic_reference: `p23-qr-browser-${bank.name.toLowerCase()}-${role}-${randomUUID()}` },
    },
    "synthetic customer onboarding",
  );
  const customer = requireStatus(result, 201, bank.name);
  const accountId = customer.accounts?.[0]?.account_id;
  assert.ok(customer.access_token && accountId, `${bank.name}: customer onboarding omitted required fixture fields`);
  return { token: customer.access_token, accountId };
}

async function createDynamicQr(bank, receiver) {
  const keyResult = await requestJson(
    `${bank.apiUrl}/v1/keys`,
    {
      method: "POST",
      token: receiver.token,
      idempotencyKey: `p23-qr-key-${randomUUID()}`,
      body: {
        accountId: receiver.accountId,
        keyType: "RANDOM",
        keyValue: `p23-qr-browser-${randomUUID()}`,
        accountKind: "PERSONAL",
      },
    },
    "customer-owned key creation",
  );
  const key = requireStatus(keyResult, 201, bank.name);
  assert.ok(key.keyId, `${bank.name}: key creation omitted keyId`);

  const qrResult = await requestJson(
    `${bank.apiUrl}/v1/keys/${encodeURIComponent(key.keyId)}/qr/dynamic`,
    {
      method: "POST",
      token: receiver.token,
      body: {
        amountMinor: PAYMENT_AMOUNT_MINOR,
        reference: `p23-qr-browser-${randomUUID()}`,
        expiresAt: new Date(Date.now() + 30 * 60 * 1000).toISOString(),
      },
    },
    "dynamic QR creation",
  );
  const qr = requireStatus(qrResult, 201, bank.name);
  assert.ok(typeof qr.payload === "string" && qr.payload.trim(), `${bank.name}: dynamic QR payload is missing`);
  return qr.payload;
}

async function fundCustomer(bank, payer) {
  const result = await requestJson(
    `${bank.apiUrl}/internal/v1/sandbox/funding`,
    {
      method: "POST",
      token: fundingToken,
      idempotencyKey: `p23-qr-fund-${randomUUID()}`,
      body: { account_id: payer.accountId, amount_minor: FUNDING_AMOUNT_MINOR },
    },
    "isolated sandbox funding",
  );
  requireStatus(result, 201, bank.name);
}

async function readBalance(bank, customer, accountId) {
  const result = await requestJson(
    `${bank.apiUrl}/v1/accounts/${encodeURIComponent(accountId)}/balance`,
    { token: customer.token },
    "customer-scoped balance read",
  );
  return requireStatus(result, 200, bank.name);
}

async function waitForBalances(bank, payer, receiver) {
  const deadline = Date.now() + 10_000;
  let lastPayer = null;
  let lastReceiver = null;
  while (Date.now() < deadline) {
    lastPayer = await readBalance(bank, payer, payer.accountId);
    lastReceiver = await readBalance(bank, receiver, receiver.accountId);
    if (
      Number(lastPayer.balance_minor) === FUNDING_AMOUNT_MINOR - PAYMENT_AMOUNT_MINOR &&
      Number(lastPayer.available_balance_minor) === FUNDING_AMOUNT_MINOR - PAYMENT_AMOUNT_MINOR &&
      Number(lastReceiver.balance_minor) === PAYMENT_AMOUNT_MINOR &&
      Number(lastReceiver.available_balance_minor) === PAYMENT_AMOUNT_MINOR
    ) return;
    await new Promise((resolve) => setTimeout(resolve, 200));
  }
  throw new Error(`${bank.name}: public balances did not reflect the single QR payment`);
}

async function runBrowserPayment(browser, bank, payer, receiver, payload) {
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 } });
  const pageErrors = [];
  page.on("pageerror", (error) => pageErrors.push(error.name));
  try {
    await page.goto(bank.uiUrl, { waitUntil: "domcontentloaded", timeout: 30_000 });
    await page.getByLabel(bank.customerTokenLabel).fill(payer.token);
    await page.getByRole("button", { name: "Consultar cuentas" }).click();
    const accountSelector = bank.name === "Oriente"
      ? page.getByRole("combobox", { name: "Cuenta", exact: true })
      : page.getByRole("combobox", { name: "Cuenta de origen", exact: true });
    await accountSelector.waitFor({ state: "visible", timeout: 15_000 });
    await accountSelector.selectOption(payer.accountId);
    await page.waitForFunction((accountId) => [...document.querySelectorAll("select")].some((select) => select.value === accountId), payer.accountId);

    await page.getByLabel("Payload del QR").fill(payload);
    const staticAmountField = page.getByLabel("Importe en USD (solo QR estático)");
    if (await staticAmountField.count()) await staticAmountField.fill("");
    const verifyButton = page.getByRole("button", { name: "Validar QR" });
    if (await verifyButton.count()) {
      await verifyButton.click();
      await page.getByText("QR validado", { exact: false }).waitFor({ state: "visible", timeout: 10_000 });
    }

    let paymentRequest;
    try {
      const paymentRequestPromise = page.waitForRequest((request) => {
        try {
          return new URL(request.url()).pathname === "/api/v1/qr/payments" && request.method() === "POST";
        } catch {
          return false;
        }
      }, { timeout: 15_000 });
      await page.getByRole("button", { name: "Pagar QR" }).click();
      paymentRequest = await paymentRequestPromise;
    } catch (error) {
      const diagnostics = await page.evaluate(() => {
        const paymentButtons = [...document.querySelectorAll("button")].filter((button) => button.textContent?.trim() === "Pagar QR");
        return {
          paymentButtonCount: paymentButtons.length,
          paymentButtonsDisabled: paymentButtons.map((button) => button.disabled),
          payloadLengths: [...document.querySelectorAll("textarea")].map((textarea) => textarea.value.length),
          selectedAccountCount: [...document.querySelectorAll("select")].filter((select) => Boolean(select.value)).length,
          alertCount: document.querySelectorAll('[role="alert"]').length,
          isSecureContext: globalThis.isSecureContext,
          randomUUIDAvailable: typeof globalThis.crypto?.randomUUID === "function",
          getRandomValuesAvailable: typeof globalThis.crypto?.getRandomValues === "function",
        };
      });
      diagnostics.pageErrorNames = pageErrors;
      throw new Error(`${bank.name}: no QR payment request was emitted; safe browser diagnostics ${JSON.stringify(diagnostics)}; ${error instanceof Error ? error.message : "unknown browser error"}`);
    }
    const requestHeaders = await paymentRequest.allHeaders();
    const requestBody = paymentRequest.postDataJSON();
    assert.ok(requestHeaders.authorization === `Bearer ${payer.token}`, `${bank.name}: browser did not use the customer's bearer`);
    assert.ok(requestHeaders["idempotency-key"], `${bank.name}: QR payment omitted Idempotency-Key`);
    assert.ok(requestBody.source_account_id === payer.accountId, `${bank.name}: QR request used a different source account`);
    assert.ok(requestBody.payload === payload, `${bank.name}: QR request changed the verified payload`);
    assert.ok(requestBody.amount_minor == null, `${bank.name}: dynamic QR unexpectedly sent a second amount`);

    const paymentResponse = await paymentRequest.response();
    assert.ok(paymentResponse, `${bank.name}: QR payment request had no HTTP response`);
    assert.equal(paymentResponse.status(), 200, `${bank.name}: local QR payment did not return HTTP 200`);
    const payment = await paymentResponse.json();
    assert.equal(payment.state, "COMPLETED", `${bank.name}: local QR response did not report COMPLETED`);
    assert.ok(payment.transfer_id && payment.journal_id, `${bank.name}: local QR response omitted durable local identifiers`);
    await page.getByText("Pago local completado", { exact: false }).waitFor({ state: "visible", timeout: 10_000 });

    const replayResult = await requestJson(
      `${bank.apiUrl}/v1/qr/payments`,
      {
        method: "POST",
        token: payer.token,
        idempotencyKey: requestHeaders["idempotency-key"],
        body: requestBody,
      },
      "same-key payment replay",
    );
    const replay = requireStatus(replayResult, 200, bank.name);
    assert.ok(replay.transfer_id === payment.transfer_id, `${bank.name}: same-key replay changed transfer identity`);
    await waitForBalances(bank, payer, receiver);
    assert.equal(pageErrors.length, 0, `${bank.name}: browser page raised an uncaught error`);
    console.log(`${bank.name}: real browser QR payment and customer-visible balances passed`);
  } finally {
    await page.close();
  }
}

async function main() {
  await ensureNetworkRegistry();
  const browser = await chromium.launch({ headless: true, args: ["--no-sandbox"] });
  try {
    for (const bank of banks) {
      const payer = await createCustomer(bank, "payer");
      const receiver = await createCustomer(bank, "receiver");
      await fundCustomer(bank, payer);
      const payload = await createDynamicQr(bank, receiver);
      await runBrowserPayment(browser, bank, payer, receiver, payload);
    }
  } finally {
    await browser.close();
  }
}

await main();
