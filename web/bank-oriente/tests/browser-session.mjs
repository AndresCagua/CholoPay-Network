export function customerSession() {
  return {
    signinRedirect: async () => {},
    signinRedirectCallback: async () => {
      globalThis.__syntheticOidcCallbackCount = (globalThis.__syntheticOidcCallbackCount ?? 0) + 1;
      if (globalThis.__syntheticOidcCallbackCount > 1) throw new Error("synthetic OIDC callback may be consumed once");
    },
    removeUser: async () => {},
  };
}

export async function activeCustomerAccessToken() {
  return "synthetic-browser-customer-token";
}
