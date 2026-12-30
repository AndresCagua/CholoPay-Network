import { UserManager, WebStorageStateStore } from "oidc-client-ts";
class MemoryStorage implements Storage {
  private values = new Map<string, string>(); get length() { return this.values.size; }
  clear() { this.values.clear(); } getItem(key: string) { return this.values.get(key) ?? null; }
  key(index: number) { return [...this.values.keys()][index] ?? null; } removeItem(key: string) { this.values.delete(key); }
  setItem(key: string, value: string) { this.values.set(key, value); }
}
let manager: UserManager | undefined;
export function customerSession() {
  const issuer = (globalThis as typeof globalThis & { __OIDC_ISSUER__?: string }).__OIDC_ISSUER__;
  if (!manager) manager = new UserManager({ authority: issuer ?? "http://localhost:8180/realms/cholopay-local", client_id: "wallet-web", redirect_uri: `${location.origin}/oidc/callback`, response_type: "code", scope: "openid profile", userStore: new WebStorageStateStore({ store: new MemoryStorage() }), automaticSilentRenew: false, monitorSession: false });
  return manager;
}
export async function completeCustomerCallback() { await customerSession().signinRedirectCallback(); location.replace("/"); }
export async function activeCustomerAccessToken() { const user = await customerSession().getUser(); if (!user || user.expired || !user.access_token) { await customerSession().removeUser(); return null; } return user.access_token; }
