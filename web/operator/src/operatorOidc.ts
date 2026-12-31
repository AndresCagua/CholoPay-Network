import { UserManager, WebStorageStateStore } from "oidc-client-ts";

class MemoryStorage implements Storage {
  private values = new Map<string, string>();
  get length() { return this.values.size; }
  clear() { this.values.clear(); }
  getItem(key: string) { return this.values.get(key) ?? null; }
  key(index: number) { return [...this.values.keys()][index] ?? null; }
  removeItem(key: string) { this.values.delete(key); }
  setItem(key: string, value: string) { this.values.set(key, value); }
}

const env = (import.meta as ImportMeta & { env?: Record<string, string | undefined> }).env ?? {};
const manager = new UserManager({
  authority: env.VITE_OPERATOR_OIDC_ISSUER ?? "http://localhost:8180/realms/cholopay-local",
  client_id: env.VITE_OPERATOR_OIDC_CLIENT_ID ?? "operator-web",
  redirect_uri: `${window.location.origin}/oidc/callback`,
  response_type: "code",
  scope: "openid profile",
  userStore: new WebStorageStateStore({ store: new MemoryStorage() }),
  automaticSilentRenew: false,
  monitorSession: false,
});
const apiBase = env.VITE_OPERATOR_API_BASE_URL ?? "http://localhost:8181";

export interface OperatorSession { subject: string; roles: string[]; expires_at: number; }

export function singleFlight<T>(operation: () => Promise<T>): () => Promise<T> {
  let pending: Promise<T> | undefined;
  return () => {
    if (pending) return pending;
    let current: Promise<T>;
    try {
      current = operation();
    } catch (error) {
      current = Promise.reject(error);
    }
    pending = current;
    current.then(
      () => { if (pending === current) pending = undefined; },
      () => { if (pending === current) pending = undefined; },
    );
    return current;
  };
}

export async function beginOperatorLogin(): Promise<void> {
  await manager.signinRedirect();
}

export const finishOperatorLogin = singleFlight(async (): Promise<OperatorSession> => {
  const user = await manager.signinRedirectCallback();
  if (user.expired || !user.access_token) throw new Error("La sesión del proveedor venció o no contiene un token de acceso.");
  const response = await fetch(`${apiBase}/oidc/v1/operator/session`, {
    headers: { Accept: "application/json", Authorization: `Bearer ${user.access_token}` },
    cache: "no-store",
  });
  if (!response.ok) throw new Error(response.status === 403
    ? "Esta identidad no tiene el rol de operador asignado."
    : "No fue posible validar la sesión del operador.");
  return await response.json() as OperatorSession;
});

export async function endOperatorLogin(): Promise<void> {
  await manager.removeUser();
}

export function isOperatorCallback(): boolean { return window.location.pathname === "/oidc/callback"; }
