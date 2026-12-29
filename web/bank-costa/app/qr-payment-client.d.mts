export class QrPaymentApiError extends Error { status: number; }
export function classifyQrPaymentError(error: unknown): "UNKNOWN_PENDING_RECONCILIATION" | null;
export function createQrPaymentIdempotencyKey(cryptoApi?: Partial<Pick<Crypto, "randomUUID" | "getRandomValues">>): string;
export function createQrPaymentApi(apiBaseUrl?: string, customerToken?: string, fetcher?: typeof fetch): {
  pay(input: { sourceAccountId: string; payload: string; amountMinor?: number }, idempotencyKey: string): Promise<Record<string, unknown>>;
};
