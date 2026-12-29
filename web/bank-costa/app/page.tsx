"use client";

import { useRef, useState, type FormEvent } from "react";
import { createAccountClient, type BankAccount, type Movement } from "./account-client.mjs";
import { createTransferApi, COSTA_PARTICIPANT_ID, stateLabels, TransferApiError } from "./transfers";
import { classifyQrPaymentError, createQrPaymentApi, createQrPaymentIdempotencyKey } from "./qr-payment-client.mjs";
import type { TransferInput, TransferReadModel } from "./transfers";

type QrPaymentInput = { sourceAccountId: string; payload: string; amountMinor?: number };
type QrPaymentResult = { transfer_id: string; state: string; amount_minor?: number; currency?: string; journal_id?: string | null; event_id?: string | null; reference?: string | null };

function formatMinor(amount: number, currency: string) {
  return new Intl.NumberFormat("es-EC", { style: "currency", currency }).format(amount / 100);
}

function TransferCard({ transfer }: { transfer: TransferReadModel }) {
  return <article className="transfer-card" aria-labelledby={`transfer-${transfer.transaction_id}`}>
    <div className="card-heading"><div><p className="eyebrow">Transferencia local</p><h3 id={`transfer-${transfer.transaction_id}`}>{transfer.transaction_id}</h3></div><span className="state-badge">{stateLabels[transfer.state]}</span></div>
    <div className="amount-row"><div><p className="label">Importe</p><p className="amount">{formatMinor(transfer.amount_minor, transfer.currency)}</p></div><div><p className="label">Dirección</p><p>{transfer.direction === "DEBIT" ? "Salida" : "Entrada"}</p></div></div>
    <p className="participants">{transfer.source_account_id} → {transfer.destination_account_id}</p>
    <dl className="metadata"><div><dt>Cuenta consultada</dt><dd>{transfer.direction === "DEBIT" ? transfer.source_account_id : transfer.destination_account_id}</dd></div><div><dt>Journal</dt><dd>{transfer.journal_id}</dd></div><div><dt>Creada</dt><dd>{transfer.created_at}</dd></div></dl>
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
  const [transferNextCursor, setTransferNextCursor] = useState<string | null>(null);
  const [transferError, setTransferError] = useState<string | null>(null);
  const [transferNotice, setTransferNotice] = useState<string | null>(null);
  const [transferLoading, setTransferLoading] = useState(false);
  const [qrPayload, setQrPayload] = useState("");
  const [qrAmount, setQrAmount] = useState("");
  const [qrPayment, setQrPayment] = useState<QrPaymentResult | null>(null);
  const [qrPending, setQrPending] = useState<QrPaymentInput | null>(null);
  const [qrKey, setQrKey] = useState<string | null>(null);
  const [qrLoading, setQrLoading] = useState(false);
  const [qrError, setQrError] = useState<string | null>(null);
  const [transferDestination, setTransferDestination] = useState("");
  const [transferAmount, setTransferAmount] = useState("");
  const [pendingTransfer, setPendingTransfer] = useState<TransferInput | null>(null);
  const [pendingTransferKey, setPendingTransferKey] = useState<string | null>(null);
  const loadGeneration = useRef(0);

  async function loadAccount(accountId: string, token: string, append = false, cursor: string | null = null) {
    const requestId = append ? loadGeneration.current : ++loadGeneration.current;
    const api = createAccountClient("/api", token);
    if (append) setMoreLoading(true); else {
      setAccountLoading(true);
      setBalance(null);
      setMovements([]);
      setNextCursor(null);
      setTransfers(null);
      setTransferNextCursor(null);
      setTransferError(null);
      setTransferLoading(false);
    }
    setAccountError(null);
    try {
      const [accountBalance, page] = await Promise.all([
        api.getBalance(accountId),
        api.getMovements(accountId, { limit: 25, cursor }),
      ]);
      if (requestId !== loadGeneration.current) return;
      setSelectedAccountId(accountId);
      setBalance(accountBalance);
      setMovements((current) => append ? [...current, ...page.data] : page.data);
      setNextCursor(page.next_cursor);
      if (!append) {
        setTransferLoading(true);
        try {
          const transferPage = await createTransferApi("/api", token).read(accountId, { limit: 25 });
          if (requestId !== loadGeneration.current) return;
          setTransfers(transferPage.data);
          setTransferNextCursor(transferPage.next_cursor);
        } catch (transferReason) {
          if (requestId !== loadGeneration.current) return;
          setTransfers([]);
          setTransferNextCursor(null);
          setTransferError(transferReason instanceof Error ? transferReason.message : "No se pudo consultar el historial de transferencias");
        } finally { if (requestId === loadGeneration.current) setTransferLoading(false); }
      }
    } catch (reason) {
      if (requestId === loadGeneration.current) setAccountError(reason instanceof Error ? reason.message : "No se pudieron consultar los movimientos");
    } finally {
      if (requestId === loadGeneration.current) { setAccountLoading(false); setMoreLoading(false); }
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
    setTransfers(null);
    setTransferNextCursor(null);
    setTransferError(null);
    setTransferNotice(null);
    setTransferDestination("");
    setTransferAmount("");
    setQrPayload("");
    setQrAmount("");
    setQrPayment(null);
    setQrPending(null);
    setQrKey(null);
    setQrError(null);
    setPendingTransfer(null);
    setPendingTransferKey(null);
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
    setTransfers(null);
    setTransferNextCursor(null);
    setTransferError(null);
    setTransferNotice(null);
    setTransferDestination("");
    setTransferAmount("");
    setQrPayload("");
    setQrAmount("");
    setQrPayment(null);
    setQrPending(null);
    setQrKey(null);
    setQrError(null);
    setPendingTransfer(null);
    setPendingTransferKey(null);
  }

  async function sendQrPayment(input: QrPaymentInput, key: string) {
    setQrLoading(true);
    setQrError(null);
    try {
      const result = await createQrPaymentApi("/api", activeToken).pay(input, key) as QrPaymentResult;
      setQrPayment(result);
      if (result.state === "PENDING" || result.state === "UNKNOWN_PENDING_RECONCILIATION") {
        setQrPending(input);
        setQrKey(key);
      } else {
        setQrPending(null);
        setQrKey(null);
        if (result.state === "COMPLETED" || result.state === "REJECTED") {
          setQrPayload("");
          setQrAmount("");
        }
      }
      if (result.state === "COMPLETED" && result.journal_id) await loadAccount(input.sourceAccountId, activeToken);
    } catch (reason) {
      const unconfirmedState = classifyQrPaymentError(reason);
      setQrPayment(unconfirmedState ? { transfer_id: "unknown", state: unconfirmedState } : null);
      setQrPending(input);
      setQrKey(key);
      setQrError(reason instanceof Error ? reason.message : "No se pudo procesar el pago QR");
    } finally { setQrLoading(false); }
  }

  async function submitQrPayment(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const rawAmount = qrAmount.trim();
    const amount = rawAmount === "" ? undefined : Number(rawAmount);
    const amountMinor = amount === undefined ? undefined : Math.round(amount * 100);
    if (!activeToken || !selectedAccountId || !qrPayload.trim() || (amount !== undefined && (amountMinor === undefined || !Number.isFinite(amount) || amount <= 0 || !Number.isSafeInteger(amountMinor) || Math.abs(amount * 100 - amountMinor) > 1e-6))) {
      setQrError("Ingresa un payload QR y un importe positivo con hasta dos decimales.");
      return;
    }
    const input: QrPaymentInput = { sourceAccountId: selectedAccountId, payload: qrPayload.trim(), ...(amountMinor === undefined ? {} : { amountMinor }) };
    await sendQrPayment(input, createQrPaymentIdempotencyKey());
  }

  async function retryQrPayment() {
    if (qrPending && qrKey) await sendQrPayment(qrPending, qrKey);
  }

  async function sendTransfer(input: TransferInput, key: string) {
    setTransferLoading(true);
    setTransferError(null);
    setTransferNotice(null);
    try {
      const result = await createTransferApi("/api", activeToken).create(input, key);
      setTransferNotice(`Transferencia local completada: ${result.transaction_id}`);
      setPendingTransfer(null);
      setPendingTransferKey(null);
      setTransferDestination("");
      setTransferAmount("");
      await loadAccount(input.sourceAccountId, activeToken);
    } catch (reason) {
      if (reason instanceof TransferApiError && reason.status < 500) {
        setPendingTransfer(null);
        setPendingTransferKey(null);
      }
      setTransferError(reason instanceof Error ? reason.message : "No se pudo confirmar la transferencia");
    } finally { setTransferLoading(false); }
  }

  async function submitTransfer(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const amount = Number(transferAmount);
    const amountMinor = Math.round(amount * 100);
    if (!activeToken || !selectedAccountId || !transferDestination.trim() || !Number.isFinite(amount) || amount <= 0 || !Number.isSafeInteger(amountMinor) || Math.abs(amount * 100 - amountMinor) > 1e-6) {
      setTransferError("Ingresa una cuenta destino y un importe positivo con hasta dos decimales.");
      return;
    }
    const input: TransferInput = { sourceAccountId: selectedAccountId, destinationAccountId: transferDestination.trim(), amountMinor, currency: selectedAccount?.currency ?? "USD" };
    const key = globalThis.crypto.randomUUID();
    setPendingTransfer(input);
    setPendingTransferKey(key);
    await sendTransfer(input, key);
  }

  async function retryPendingTransfer() {
    if (pendingTransfer && pendingTransferKey) await sendTransfer(pendingTransfer, pendingTransferKey);
  }

  async function loadMoreTransfers() {
    if (!activeToken || !selectedAccountId || !transferNextCursor) return;
    setTransferLoading(true);
    setTransferError(null);
    try {
      const page = await createTransferApi("/api", activeToken).read(selectedAccountId, { limit: 25, cursor: transferNextCursor });
      setTransfers((current) => [...(current ?? []), ...page.data]);
      setTransferNextCursor(page.next_cursor);
    } catch (reason) { setTransferError(reason instanceof Error ? reason.message : "No se pudieron cargar más transferencias"); }
    finally { setTransferLoading(false); }
  }

  const selectedAccount = accounts.find((account) => account.account_id === selectedAccountId);

  return <main className="shell">
    <header className="page-header"><div><p className="brand">CholoPay Network / Costa</p><h1>Banco Costa</h1><p className="intro">Cuentas y movimientos consultados desde la API bancaria del participante.</p></div><span className="scope-pill">{COSTA_PARTICIPANT_ID}</span></header>
    <section aria-labelledby="accounts-heading">
      <div className="section-heading"><h2 id="accounts-heading">Cuentas, saldo y movimientos</h2><span>Solo cuentas del cliente autenticado</span></div>
      <form className="customer-form" onSubmit={connectCustomer}>
        <label htmlFor="customer-token">Token sintético del cliente</label>
        <input id="customer-token" aria-label="Token sintético del cliente" type="password" autoComplete="off" value={customerToken} onChange={(event) => setCustomerToken(event.target.value)} disabled={pendingTransfer !== null || accountLoading || transferLoading} />
        <button type="submit" disabled={accountLoading || transferLoading || !customerToken.trim() || pendingTransfer !== null}>{accountLoading ? "Consultando…" : "Consultar cuentas"}</button>
        {activeToken && <button type="button" className="secondary-button" onClick={clearCustomer} disabled={pendingTransfer !== null || accountLoading || transferLoading}>Cerrar sesión</button>}
      </form>
      <p className="notice">El token queda solo en memoria durante esta sesión. No ingreses tokens administrativos; se requiere el access token de un cliente sintético.</p>
      {accountError && <p className="error" role="alert">{accountError}</p>}
      {accounts.length > 0 && <label className="account-picker">Cuenta
        <select aria-label="Cuenta de origen" value={selectedAccountId} onChange={(event) => void loadAccount(event.target.value, activeToken)} disabled={pendingTransfer !== null || accountLoading || transferLoading}>
          {accounts.map((account) => <option key={account.account_id} value={account.account_id}>{account.account_id} · {account.currency}</option>)}
        </select>
      </label>}
      {accountLoading && <p role="status">Cargando saldo y movimientos…</p>}
      {selectedAccount && balance && <article className="balance-card"><div><p className="label">Saldo disponible</p><p className="amount">{formatMinor(balance.available_balance_minor, balance.currency)}</p></div><div><p className="label">Saldo contable</p><p className="amount">{formatMinor(balance.balance_minor, balance.currency)}</p></div><p className="account-id">Cuenta {selectedAccount.account_id}</p></article>}
      {selectedAccount && <div className="movements-panel"><h3>Movimientos</h3>{movements.length === 0 && !accountLoading ? <p>No hay movimientos para esta cuenta.</p> : movements.map((movement) => <article className="movement-row" key={movement.id}><div><strong>{movement.direction === "CREDIT" ? "Crédito" : "Débito"}</strong><span>{movement.created_at}</span></div><span>{formatMinor(movement.amount_minor, movement.currency)}</span></article>)}{nextCursor && <button type="button" disabled={moreLoading} onClick={() => void loadAccount(selectedAccountId, activeToken, true, nextCursor)}>{moreLoading ? "Cargando…" : "Ver más movimientos"}</button>}</div>}
    </section>
    <section aria-labelledby="qr-heading" className="qr-panel">
      <div className="section-heading"><h2 id="qr-heading">Pagar con QR</h2><span>Solicitud protegida por tu sesión de cliente</span></div>
      <p className="notice">Pegá el payload del QR CholoKey. El token permanece en memoria y no se muestra. Una respuesta HTTP no prueba liquidación interbancaria.</p>
      <form className="qr-form" onSubmit={submitQrPayment}>
        <label htmlFor="qr-payload">Payload del QR<textarea id="qr-payload" value={qrPayload} onChange={(event) => setQrPayload(event.target.value)} disabled={qrLoading || qrPending !== null} placeholder="Pegá el payload del QR" /></label>
        <label htmlFor="qr-amount">Importe en USD (solo QR estático)<input id="qr-amount" inputMode="decimal" value={qrAmount} onChange={(event) => setQrAmount(event.target.value)} disabled={qrLoading || qrPending !== null} placeholder="Ej.: 12.50" /></label>
        <div className="qr-actions"><button type="submit" disabled={qrLoading || qrPending !== null || !activeToken || !selectedAccountId}>{qrLoading ? "Enviando…" : "Pagar QR"}</button>{qrPayment?.state === "UNKNOWN_PENDING_RECONCILIATION" && qrPending && qrKey && <button type="button" className="secondary-button" onClick={() => void retryQrPayment()} disabled={qrLoading}>Reintentar con la misma clave</button>}</div>
      </form>
      {qrError && <p className="error" role="alert">{qrError}</p>}
      {qrPayment && <div className={`qr-status ${qrPayment.state === "UNKNOWN_PENDING_RECONCILIATION" ? "qr-status-unknown" : ""}`} role="status" aria-live="polite">
        <p className="label">Estado del pago QR</p><strong>{qrPayment.state}</strong>
        {qrPayment.state === "PENDING" && <p>El pago sigue pendiente. Esta respuesta no confirma liquidación ni crédito al destinatario.</p>}
        {qrPayment.state === "UNKNOWN_PENDING_RECONCILIATION" && <p>No vuelvas a pagar. Conservá la clave y reintentá la misma solicitud para reconciliar; un error de transporte tampoco es un rechazo.</p>}
        {qrPayment.state === "REJECTED" && <p>El banco informó un rechazo terminal. Recién entonces podés iniciar otra solicitud.</p>}
        {qrPayment.state === "COMPLETED" && <p>Pago local completado con journal durable: <span className="account-id">{qrPayment.journal_id}</span></p>}
        {qrPayment.transfer_id !== "unknown" && <p className="account-id">Transferencia: {qrPayment.transfer_id}</p>}
      </div>}
    </section>
    <section aria-labelledby="transfers-heading">
      <div className="section-heading"><h2 id="transfers-heading">Transferencias de esta cuenta</h2><span>{transfers?.length ?? 0} visibles</span></div>
      {activeToken && selectedAccount && <form className="customer-form" onSubmit={submitTransfer}>
        <label htmlFor="transfer-destination">Cuenta destino del mismo cliente</label>
        <input id="transfer-destination" value={transferDestination} onChange={(event) => setTransferDestination(event.target.value)} disabled={transferLoading || pendingTransfer !== null} required />
        <label htmlFor="transfer-amount">Importe USD</label>
        <input id="transfer-amount" type="number" min="0.01" step="0.01" value={transferAmount} onChange={(event) => setTransferAmount(event.target.value)} disabled={transferLoading || pendingTransfer !== null} required />
        <button type="submit" disabled={transferLoading || pendingTransfer !== null}>{transferLoading ? "Enviando…" : "Enviar transferencia"}</button>
      </form>}
      {pendingTransfer && pendingTransferKey && <p className="notice" role="status">El resultado quedó incierto. Reintenta la misma solicitud para reutilizar su clave de idempotencia. <button type="button" disabled={transferLoading} onClick={() => void retryPendingTransfer()}>Reintentar misma solicitud</button></p>}
      {transferNotice && <p className="notice" role="status">{transferNotice}</p>}
      {transferError && <p className="error" role="alert">{transferError}</p>}
      {transferLoading ? <p role="status">Cargando transferencias…</p> : transfers === null && !transferError ? <p role="status">Ingresa un token sintético de cliente para consultar el historial.</p> : transfers?.length === 0 && !transferError ? <p>No hay transferencias para esta cuenta autenticada.</p> : transfers?.map((transfer) => <TransferCard key={transfer.transaction_id} transfer={transfer} />)}
      {transferNextCursor && <button type="button" disabled={transferLoading} onClick={() => void loadMoreTransfers()}>{transferLoading ? "Cargando…" : "Ver más transferencias"}</button>}
    </section>
    <p className="notice">La interfaz consulta APIs del banco; no accede a PostgreSQL ni modifica el ledger.</p>
  </main>;
}
