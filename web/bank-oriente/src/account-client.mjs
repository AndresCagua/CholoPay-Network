const toMessage = (body, status) => {
  if (body && typeof body.message === "string" && body.message.trim()) return body.message;
  if (body && typeof body.detail === "string" && body.detail.trim()) return body.detail;
  return `La API bancaria devolvió ${status}`;
};

export function createAccountClient(apiBaseUrl = "/api", customerToken, fetcher = globalThis.fetch) {
  const base = apiBaseUrl.replace(/\/+$/, "");
  const request = async (path) => {
    const token = customerToken?.trim();
    if (!token) throw new Error("Se requiere un customer token sintético");
    const response = await fetcher(`${base}${path}`, { headers: { Accept: "application/json", Authorization: `Bearer ${token}` }, cache: "no-store" });
    let body;
    try { body = await response.json(); } catch (error) {
      if (response.ok) throw error;
      body = null;
    }
    if (!response.ok) throw new Error(toMessage(body, response.status));
    return body;
  };
  return {
    async listAccounts() {
      const result = await request("/v1/accounts");
      if (!result || !Array.isArray(result.accounts)) throw new Error("La API bancaria devolvió una lista de cuentas inválida");
      return result;
    },
    async getBalance(accountId) {
      if (!accountId) throw new Error("Se requiere accountId");
      return await request(`/v1/accounts/${encodeURIComponent(accountId)}/balance`);
    },
    async getMovements(accountId, { limit = 25, cursor = null } = {}) {
      if (!accountId) throw new Error("Se requiere accountId");
      if (!Number.isInteger(limit) || limit < 1 || limit > 100) throw new Error("El límite de movimientos debe estar entre 1 y 100");
      const query = new URLSearchParams({ limit: String(limit) });
      if (cursor !== null) query.set("cursor", cursor);
      return await request(`/v1/accounts/${encodeURIComponent(accountId)}/movements?${query.toString()}`);
    },
  };
}
