import type { TransferHistoryItem } from "./transfer-client.mjs";

export { createTransferApi, TransferApiError } from "./transfer-client.mjs";
export type { TransferDirection, TransferHistoryItem, TransferHistoryPage, TransferInput, TransferResult } from "./transfer-client.mjs";
export const COSTA_PARTICIPANT_ID = "bank-costa" as const;
export type TransferReadModel = TransferHistoryItem;
export const stateLabels: Record<TransferReadModel["state"], string> = { COMPLETED: "Completada (transferencia local)" };
