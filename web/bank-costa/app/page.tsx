"use client";

import { useEffect, useState, type FormEvent } from "react";
import { createAccountClient, type BankAccount, type Movement } from "./account-client.mjs";
import { createTransferApi, COSTA_PARTICIPANT_ID, stateLabels, type TransferReadModel } from "./transfers";

function formatMinor(amount: number, currency: string) {
  return new Intl.NumberFormat("es-EC", { style: "currency", currency }).format(amount / 100);
}

function TransferCard({ transfer }: { transfer: TransferReadModel }) {
  return <article className="transfer-card" aria-labelledby={`transfer-${transfer.transfer_id}`}>
    <div className="card-heading"><div><p className="eyebrow">Modelo de lectura de transferencias</p><h3 id={`transfer-${transfer.transfer_id}`}>{transfer.transfer_id}</h3></div><span className="state-badge">{stateLabels[transfer.state]}</span></div>
    <div className="amount-row"><div><p className="label">Importe</p><p className="amount">{formatMinor(transfer.amount_minor, transfer.currency)}</p></div><div><p className="label">Estado actual</p><p>{transfer.state}</p></div></div>
    <p className="participants">{transfer.source_participant_id} → {transfer.destination_participant_id}</p>
    <dl className="metadata"><div><dt>Clave de idempotencia</dt><dd>{transfer.idempotency_key}</dd></div><div><dt>Creada</dt><dd>{transfer.created_at}</dd></div><div><dt>Liquidada</dt><dd>{transfer.settled_at ?? "No liquidada"}</dd></div></dl>
  </article>;
}

export default function Home() {
  const [customerToken, setCustomerToken] = useState("");
  const [activeToken, setActiveToken] = useState("");
  const [accounts, setAccounts] = useState<BankAccount[]>([]);
  const [selectedAccountId, setSelectedAccountId] = useState("");
  const [balance, setBalance] = useState<BankAccount | null>(null);
  const [movements, setMovements] = useState<Movement[]>([]);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [accountLoading, setAccountLoading] = useState(false);
  const [moreLoading, setMoreLoading] = useState(false);
  const [accountError, setAccountError] = useState<string | null>(null);
  const [transfers, setTransfers] = useState<TransferReadModel[] | null>(null);
  const [transferError, setTransferError] = useState<string | null>(null);

  useEffect(() => {
    createTransferApi().read().then(setTransfers).catch((reason: unknown) => setTransferError(reason instanceof Error ? reason.message : "La API de transferencias no está disponible"));
  }, []);

  async function loadAccount(accountId: string, token: string, append = false, cursor: string | null = null) {
    const api = createAccountClient("/api", token);
    if (append) setMoreLoading(true); else setAccountLoading(true);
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
      setAccountLoading(false);
      setMoreLoading(false);
    }
  }

  async function connectCustomer(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const token = customerToken.trim();
    setAccountLoading(true);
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
      setAccountLoading(false);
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

  return <main className="shell">
    <header className="page-header"><div><p className="brand">CholoPay Network / Costa</p><h1>Banco Costa</h1><p className="intro">Cuentas y movimientos consultados desde la API bancaria del participante.</p></div><span className="scope-pill">{COSTA_PARTICIPANT_ID}</span></header>
    <section aria-labelledby="accounts-heading">
      <div className="section-heading"><h2 id="accounts-heading">Cuentas, saldo y movimientos</h2><span>Solo cuentas del cliente autenticado</span></div>
      <form className="customer-form" onSubmit={connectCustomer}>
        <label htmlFor="customer-token">Token sintético del cliente</label>
        <input id="customer-token" aria-label="Token sintético del cliente" type="password" autoComplete="off" value={customerToken} onChange={(event) => setCustomerToken(event.target.value)} />
        <button type="submit" disabled={accountLoading || !customerToken.trim()}>{accountLoading ? "Consultando…" : "Consultar cuentas"}</button>
        {activeToken && <button type="button" className="secondary-button" onClick={clearCustomer}>Cerrar sesión</button>}
      </form>
      <p className="notice">El token queda solo en memoria durante esta sesión. No ingreses tokens administrativos; se requiere el access token de un cliente sintético.</p>
      {accountError && <p className="error" role="alert">{accountError}</p>}
      {accounts.length > 0 && <label className="account-picker">Cuenta
        <select aria-label="Cuenta" value={selectedAccountId} onChange={(event) => void loadAccount(event.target.value, activeToken)}>
          {accounts.map((account) => <option key={account.account_id} value={account.account_id}>{account.account_id} · {account.currency}</option>)}
        </select>
      </label>}
      {accountLoading && <p role="status">Cargando saldo y movimientos…</p>}
      {selectedAccount && balance && <article className="balance-card"><div><p className="label">Saldo disponible</p><p className="amount">{formatMinor(balance.available_balance_minor, balance.currency)}</p></div><div><p className="label">Saldo contable</p><p className="amount">{formatMinor(balance.balance_minor, balance.currency)}</p></div><p className="account-id">Cuenta {selectedAccount.account_id}</p></article>}
      {selectedAccount && <div className="movements-panel"><h3>Movimientos</h3>{movements.length === 0 && !accountLoading ? <p>No hay movimientos para esta cuenta.</p> : movements.map((movement) => <article className="movement-row" key={movement.id}><div><strong>{movement.direction === "CREDIT" ? "Crédito" : "Débito"}</strong><span>{movement.created_at}</span></div><span>{formatMinor(movement.amount_minor, movement.currency)}</span></article>)}{nextCursor && <button type="button" disabled={moreLoading} onClick={() => void loadAccount(selectedAccountId, activeToken, true, nextCursor)}>{moreLoading ? "Cargando…" : "Ver más movimientos"}</button>}</div>}
    </section>
    <section aria-labelledby="transfers-heading"><div className="section-heading"><h2 id="transfers-heading">Actividad de transferencias</h2><span>{transfers?.length ?? 0} visibles</span></div>{transferError ? <p className="error" role="alert">{transferError}</p> : transfers === null ? <p role="status">Cargando transferencias…</p> : transfers.length === 0 ? <p>No hay transferencias autorizadas para Costa.</p> : transfers.map((transfer) => <TransferCard key={transfer.transfer_id} transfer={transfer} />)}</section>
    <p className="notice">La interfaz consulta APIs del banco; no accede a PostgreSQL ni modifica el ledger.</p>
  </main>;
}
