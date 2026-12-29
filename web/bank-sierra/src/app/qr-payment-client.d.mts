export type QrPaymentState = "PENDING" | "UNKNOWN_PENDING_RECONCILIATION" | "REJECTED" | "COMPLETED";
export type QrPaymentInput = { sourceAccountId: string; payload: string; amountMinor?: number };
export type QrPaymentResult = { transfer_id: string; journal_id?: string; event_id?: string; state: QrPaymentState; amount_minor?: number; currency?: string; reference?: string | null };
export class QrPaymentApiError extends Error { status: number; kind: QrPaymentState | null; code: string | null; }
export function createQrPaymentIdempotencyKey(cryptoApi?: Partial<Pick<Crypto, "randomUUID" | "getRandomValues">>): string;
export function createQrPaymentApi(apiBaseUrl?: string, customerToken?: string, fetcher?: typeof fetch): { pay(input: QrPaymentInput, idempotencyKey: string): Promise<QrPaymentResult> };
