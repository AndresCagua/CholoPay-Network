export const SIERRA_RECEIVER_ACCOUNT_ID = "00000000-0000-4000-8000-000000000013";
export const DEFAULT_RECEIVER_TOKEN = "phase20-public-receiver-token";

export interface ReceiverBalance { account_id: string; currency: string; balance_minor: number; available_balance_minor: number; }
export interface JournalEntry { account_id: string; amount_minor: number; direction: "DEBIT" | "CREDIT"; currency: string; }
export interface ReceiverJournal { journal_id: string; transaction_id: string; idempotency_key: string; correlation_id: string; entries: JournalEntry[]; created_at: string; }
export interface JournalPage { data: ReceiverJournal[]; next_cursor?: string | null; }

type RuntimeEnv = { __env?: Record<string, string> };
const env = (): Record<string, string> => (globalThis as typeof globalThis & RuntimeEnv).__env ?? {};
const syntheticJournals: readonly ReceiverJournal[] = [
  { journal_id: "journal_sierra_0002", transaction_id: "transfer_sierra_0002", idempotency_key: "idem_sierra_0002", correlation_id: "cor_sierra_0002", entries: [{ account_id: SIERRA_RECEIVER_ACCOUNT_ID, amount_minor: 200, direction: "CREDIT", currency: "USD" }], created_at: "2025-03-08T15:02:03Z" },
  { journal_id: "journal_sierra_0001", transaction_id: "transfer_sierra_0001", idempotency_key: "idem_sierra_0001", correlation_id: "cor_sierra_0001", entries: [{ account_id: SIERRA_RECEIVER_ACCOUNT_ID, amount_minor: 125, direction: "CREDIT", currency: "USD" }], created_at: "2025-03-08T14:20:04Z" },
];

export function normalizeReceiverJournals(journals: readonly (ReceiverJournal & { id?: string })[]): ReceiverJournal[] {
  return journals.map((journal) => ({ ...journal, journal_id: journal.id ?? journal.journal_id }));
}

export function createReceiverApi(accountId = env()["RECEIVER_ACCOUNT_ID"] ?? SIERRA_RECEIVER_ACCOUNT_ID, token = env()["RECEIVER_ACCESS_TOKEN"] ?? DEFAULT_RECEIVER_TOKEN, apiBaseUrl?: string) {
  const base = apiBaseUrl ?? env()["RECEIVER_API_BASE_URL"] ?? "synthetic://receiver-read";
  const normalizedToken = token.trim();
  const request = async <T>(path: string): Promise<T> => {
    const response = await fetch(`${base.replace(/\/$/, "")}${path}`, { headers: { Accept: "application/json", Authorization: `Bearer ${normalizedToken}` } });
    if (!response.ok) {
      let detail = `La API receptora devolvió ${response.status}`;
      try { const problem = await response.json() as { message?: string; detail?: string }; detail = problem.message ?? problem.detail ?? detail; } catch { /* response may not be JSON */ }
      throw new Error(detail);
    }
    return response.json() as Promise<T>;
  };
  if (base.startsWith("synthetic://")) {
    const ensureSyntheticAccess = () => {
      if (accountId !== SIERRA_RECEIVER_ACCOUNT_ID) throw new Error("La cuenta receptora sintética no está disponible");
      if (normalizedToken !== DEFAULT_RECEIVER_TOKEN) throw new Error("La autorización de la cuenta receptora sintética no es válida");
    };
    const readJournals = async (cursor?: string): Promise<JournalPage> => {
      ensureSyntheticAccess();
      return cursor ? { data: [syntheticJournals[0]], next_cursor: null } : { data: [syntheticJournals[1]], next_cursor: "synthetic-page-2" };
    };
    return {
      readBalance: async (): Promise<ReceiverBalance> => {
        ensureSyntheticAccess();
        return { account_id: accountId, currency: "USD", balance_minor: 325, available_balance_minor: 325 };
      },
      readJournals,
      async readAllJournals(): Promise<ReceiverJournal[]> {
        const journals: ReceiverJournal[] = []; let cursor: string | undefined;
        for (let pageCount = 0; pageCount < 100; pageCount += 1) {
          const current = await readJournals(cursor); journals.push(...current.data);
          if (!current.next_cursor) return journals;
          cursor = current.next_cursor;
        }
        throw new Error("La paginación receptora excedió el límite sintético");
      },
    };
  }
  const page = (cursor?: string) => `/v1/accounts/${encodeURIComponent(accountId)}/journals?limit=100${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ""}`;
  return {
    readBalance: (): Promise<ReceiverBalance> => request(`/v1/accounts/${encodeURIComponent(accountId)}/balance`),
    readJournals: (cursor?: string): Promise<JournalPage> => request(page(cursor)),
    async readAllJournals(): Promise<ReceiverJournal[]> {
      const journals: ReceiverJournal[] = []; let cursor: string | undefined;
      for (let pageCount = 0; pageCount < 100; pageCount += 1) {
        const current = await this.readJournals(cursor); journals.push(...current.data);
        if (!current.next_cursor) return journals;
        cursor = current.next_cursor;
      }
      throw new Error("La paginación receptora excedió el límite sintético");
    },
  };
}

export function journalsToCsv(journals: readonly ReceiverJournal[]): string {
  const quote = (value: unknown) => `"${String(value ?? "").replaceAll('"', '""')}"`;
  const rows = ["journal_id,transaction_id,idempotency_key,correlation_id,account_id,amount_minor,direction,currency,created_at"];
  for (const journal of journals) for (const entry of journal.entries) rows.push([journal.journal_id, journal.transaction_id, journal.idempotency_key, journal.correlation_id, entry.account_id, entry.amount_minor, entry.direction, entry.currency, journal.created_at].map(quote).join(","));
  return `${rows.join("\n")}\n`;
}
