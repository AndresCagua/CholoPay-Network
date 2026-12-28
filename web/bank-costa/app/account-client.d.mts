export interface BankAccount { account_id: string; currency: string; balance_minor: number; available_balance_minor: number; }
export interface AccountList { accounts: BankAccount[]; }
export interface Movement { id: string; journal_id: string; account_id: string; amount_minor: number; direction: "DEBIT" | "CREDIT"; currency: string; created_at: string; }
export interface MovementPage { data: Movement[]; next_cursor: string | null; }
export declare function createAccountClient(apiBaseUrl: string | undefined, customerToken: string, fetcher?: typeof fetch): {
  listAccounts(): Promise<AccountList>;
  getBalance(accountId: string): Promise<BankAccount>;
  getMovements(accountId: string, options?: { limit?: number; cursor?: string | null }): Promise<MovementPage>;
};
