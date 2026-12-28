export type TransferState = "COMPLETED";
export type TransferDirection = "DEBIT" | "CREDIT";
export interface TransferHistoryItem { transaction_id: string; journal_id: string; source_account_id: string; destination_account_id: string; amount_minor: number; currency: string; direction: TransferDirection; state: TransferState; created_at: string; }
export interface TransferHistoryPage { data: TransferHistoryItem[]; next_cursor: string | null; }
export interface TransferInput { sourceAccountId: string; destinationAccountId: string; amountMinor: number; currency?: string; correlationId?: string; }
export interface TransferResult { transaction_id: string; journal_id: string; state: TransferState; }
export class TransferApiError extends Error { status: number; }
export function createTransferApi(apiBaseUrl?: string, customerToken?: string, fetcher?: typeof fetch): { read(accountId: string, options?: { limit?: number; cursor?: string | null }): Promise<TransferHistoryPage>; create(input: TransferInput, idempotencyKey: string): Promise<TransferResult>; };
