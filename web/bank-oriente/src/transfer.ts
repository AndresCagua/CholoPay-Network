import type { TransferHistoryItem } from "./transfer-client.mjs";

export { createTransferApi, TransferApiError } from "./transfer-client.mjs";
export type { TransferDirection, TransferHistoryItem, TransferHistoryPage, TransferInput, TransferResult } from "./transfer-client.mjs";
export const BANCO_ORIENTE_PARTICIPANT_ID = "bank-oriente" as const;
export type TransferReadModel = TransferHistoryItem;
export type TransferState = TransferHistoryItem["state"];
export const transferStates: readonly TransferState[] = ["COMPLETED"];
export function formatAmount(amountMinor: number, currency: string): string { return new Intl.NumberFormat("es-EC", { style: "currency", currency, minimumFractionDigits: 2 }).format(amountMinor / 100); }
