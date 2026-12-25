import { useEffect, useState, type FormEvent } from "react";
import { createAccountClient, type BankAccount, type Movement } from "./account-client.mjs";
import { BANCO_ORIENTE_PARTICIPANT_ID, createTransferApi, formatAmount, maskIdempotencyKey, transferStates, type TransferReadModel } from "./transfer";

const stateLabels: Record<TransferReadModel["state"], string> = {
  INSTRUCTION_ACCEPTED: "Instrucción aceptada",
  FUNDS_RESERVED: "Fondos reservados",
  SETTLED: "Liquidada",
  CREDIT_PENDING: "Crédito pendiente",
  COMPLETED: "Completada",
};

function App() {
  const [customerToken, setCustomerToken] = useState("");
  const [activeToken, setActiveToken] = useState("");
  const [accounts, setAccounts] = useState<BankAccount[]>([]);
  const [selectedAccountId, setSelectedAccountId] = useState("");
  const [balance, setBalance] = useState<BankAccount | null>(null);
  const [movements, setMovements] = useState<Movement[]>([]);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const [moreLoading, setMoreLoading] = useState(false);
  const [accountError, setAccountError] = useState<string | null>(null);
  const [transfers, setTransfers] = useState<TransferReadModel[] | null>(null);
  const [transferError, setTransferError] = useState<string | null>(null);

  useEffect(() => {
    createTransferApi(BANCO_ORIENTE_PARTICIPANT_ID).read().then(setTransfers).catch((reason: unknown) => setTransferError(reason instanceof Error ? reason.message : "La API de transferencias no está disponible"));
  }, []);

  async function loadAccount(accountId: string, token: string, append = false, cursor: string | null = null) {
    const api = createAccountClient("/api", token);
    if (append) setMoreLoading(true); else setLoading(true);
    setAccountError(null);
    try {
      const [accountBalance, page] = await Promise.all([
        api.getBalance(accountId),
        api.getMovements(accountId, { limit: 25, cursor }),
      ]);
      setSelectedAccountId(accountId);
      setBalance(accountBalance);
      setMovements((current) => append ? [...current, ...page.data] : page.data);
      setNextCursor(page.next_cursor);
    } catch (reason) {
      setAccountError(reason instanceof Error ? reason.message : "No se pudieron consultar los movimientos");
    } finally {
      setLoading(false);
      setMoreLoading(false);
    }
  }

  async function connectCustomer(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const token = customerToken.trim();
    setLoading(true);
    setAccountError(null);
    setAccounts([]);
    setBalance(null);
    setMovements([]);
    setNextCursor(null);
    try {
      const { accounts: ownedAccounts } = await createAccountClient("/api", token).listAccounts();
      setActiveToken(token);
      setAccounts(ownedAccounts);
      if (ownedAccounts.length === 0) {
        setSelectedAccountId("");
        return;
      }
      await loadAccount(ownedAccounts[0].account_id, token);
    } catch (reason) {
      setAccountError(reason instanceof Error ? reason.message : "No se pudo consultar la cuenta");
    } finally {
      setLoading(false);
    }
  }

  function clearCustomer() {
    setCustomerToken("");
    setActiveToken("");
    setAccounts([]);
    setSelectedAccountId("");
    setBalance(null);
    setMovements([]);
    setNextCursor(null);
    setAccountError(null);
  }

  const selectedAccount = accounts.find((account) => account.account_id === selectedAccountId);
  const transfer = transfers?.[0] ?? null;

  return (
    <main>
      <header className="hero">
        <div>
          <p className="eyebrow">CholoPay Network · Banco Oriente</p>
          <h1>Banco Oriente</h1>
          <p className="intro">Cuentas y movimientos consultados desde la API bancaria del participante.</p>
        </div>
        <span className="readonly-badge">{BANCO_ORIENTE_PARTICIPANT_ID}</span>
      </header>

      <section aria-labelledby="accounts-heading" className="accounts-panel">
        <div className="section-heading"><div><p className="eyebrow">Consulta autenticada</p><h2 id="accounts-heading">Cuentas, saldo y movimientos</h2></div></div>
        <form className="customer-form" onSubmit={connectCustomer}>
          <label htmlFor="customer-token">Token sintético del cliente</label>
          <input id="customer-token" aria-label="Token sintético del cliente" type="password" autoComplete="off" value={customerToken} onChange={(event) => setCustomerToken(event.target.value)} />
          <button type="submit" disabled={loading || !customerToken.trim()}>{loading ? "Consultando…" : "Consultar cuentas"}</button>
          {activeToken && <button type="button" className="secondary-button" onClick={clearCustomer}>Cerrar sesión</button>}
        </form>
        <p className="fixture-note">El token queda solo en memoria. Usá un access token de cliente sintético; los tokens administrativos no son válidos aquí.</p>
        {accountError && <p className="error" role="alert">{accountError}</p>}
        {accounts.length > 0 && <label className="account-picker">Cuenta
          <select aria-label="Cuenta" value={selectedAccountId} onChange={(event) => void loadAccount(event.target.value, activeToken)}>
            {accounts.map((account) => <option key={account.account_id} value={account.account_id}>{account.account_id} · {account.currency}</option>)}
          </select>
        </label>}
        {loading && <p role="status">Cargando saldo y movimientos…</p>}
        {selectedAccount && balance && <article className="balance-card"><div><p className="eyebrow">Saldo disponible</p><p className="amount">{formatAmount(balance.available_balance_minor, balance.currency)}</p></div><div><p className="eyebrow">Saldo contable</p><p className="amount">{formatAmount(balance.balance_minor, balance.currency)}</p></div><p>Cuenta {selectedAccount.account_id}</p></article>}
        {selectedAccount && <section className="movement-list" aria-labelledby="movement-heading"><h3 id="movement-heading">Movimientos</h3>{movements.length === 0 && !loading ? <p>No hay movimientos para esta cuenta.</p> : movements.map((movement) => <article className="movement-card" key={movement.id}><div><strong>{movement.direction === "CREDIT" ? "Crédito" : "Débito"}</strong><time>{movement.created_at}</time></div><span>{formatAmount(movement.amount_minor, movement.currency)}</span></article>)}{nextCursor && <button type="button" disabled={moreLoading} onClick={() => void loadAccount(selectedAccountId, activeToken, true, nextCursor)}>{moreLoading ? "Cargando…" : "Ver más movimientos"}</button>}</section>}
      </section>

      <p className="fixture-note">La interfaz consulta APIs del banco y no accede a bases de datos.</p>
      <section aria-labelledby="transfers-heading">
        <div className="section-heading"><div><p className="eyebrow">Modelo de lectura autorizado</p><h2 id="transfers-heading">Actividad de transferencias</h2></div><span>{transfers?.length ?? 0} visibles</span></div>
        {transferError ? <p className="error" role="alert">{transferError}</p> : transfers === null ? <p role="status">Cargando transferencias…</p> : transfer ? (
          <>
            <section aria-label="Estado de la transferencia" className="state-panel"><p>Transferencia {transfer.transfer_id}</p><strong className="current-state">{stateLabels[transfer.state]}</strong><ol className="state-list">{transferStates.map((state) => <li className={state === transfer.state ? "active" : ""} key={state}>{stateLabels[state]}</li>)}</ol></section>
            <article className="transfer-card"><h3>{formatAmount(transfer.amount_minor, transfer.currency)}</h3><p>{transfer.source_participant_id} → {transfer.destination_participant_id}</p><dl className="metadata-grid"><div><dt>idempotency_key</dt><dd>{maskIdempotencyKey(transfer.idempotency_key)}</dd></div><div><dt>correlation_id</dt><dd>{transfer.correlation_id}</dd></div><div><dt>Creada</dt><dd>{transfer.created_at}</dd></div><div><dt>Liquidada</dt><dd>{transfer.settled_at ?? "No liquidada"}</dd></div></dl></article>
          </>
        ) : <p>No hay transferencias autorizadas para este participante.</p>}
      </section>
    </main>
  );
}

export default App;
