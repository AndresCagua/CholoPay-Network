// @ts-nocheck
import { strict as assert } from "node:assert";
import { test } from "node:test";
const storage = new Map<string, string>();
Object.defineProperty(globalThis, "localStorage", {
  configurable: true,
  value: {
    get length() { return storage.size; },
    clear() { storage.clear(); },
    getItem(key: string) { return storage.get(key) ?? null; },
    key(index: number) { return [...storage.keys()][index] ?? null; },
    removeItem(key: string) { storage.delete(key); },
    setItem(key: string, value: string) { storage.set(key, value); },
  },
});
Object.defineProperty(globalThis, "window", {
  configurable: true,
  value: { location: { origin: "http://localhost:3004", pathname: "/oidc/callback" } },
});
const { singleFlight } = await import("./operatorOidc.ts");

test("shares one callback result across repeated effect setup before settlement", async () => {
  let calls = 0;
  let resolve!: (value: string) => void;
  const callback = singleFlight(() => {
    calls += 1;
    return new Promise<string>((done) => { resolve = done; });
  });

  const first = callback();
  const second = callback();
  assert.equal(calls, 1);
  resolve("verified-session");
  assert.equal(await first, "verified-session");
  assert.equal(await second, "verified-session");
});

test("shares callback rejection across repeated effect setup", async () => {
  let calls = 0;
  const failure = new Error("callback failed");
  const callback = singleFlight(() => {
    calls += 1;
    return Promise.reject(failure);
  });

  const first = callback();
  const second = callback();
  assert.equal(calls, 1);
  await assert.rejects(first, (error) => error === failure);
  await assert.rejects(second, (error) => error === failure);
});
