export class QrPaymentApiError extends Error { status: number; body: Record<string, unknown> | null; }
export type QrPaymentInput = { sourceAccountId: string; payload: string; amountMinor?: number };
export function createQrPaymentIdempotencyKey(cryptoApi?: Partial<Pick<Crypto, "randomUUID" | "getRandomValues">>): string;
export function createQrPaymentApi(apiBaseUrl?: string, customerToken?: string, fetcher?: typeof fetch): {
  verify(payload: string): Promise<Record<string, unknown>>;
  pay(input: QrPaymentInput, idempotencyKey: string): Promise<Record<string, unknown>>;
};
