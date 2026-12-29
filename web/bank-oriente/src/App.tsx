import { useRef, useState, type FormEvent } from "react";
import { createAccountClient, type BankAccount, type Movement } from "./account-client.mjs";
import { BANCO_ORIENTE_PARTICIPANT_ID, createTransferApi, formatAmount, TransferApiError } from "./transfer";
import { createQrPaymentApi, createQrPaymentIdempotencyKey, QrPaymentApiError } from "./qr-payment-client.mjs";
import type { TransferInput, TransferReadModel } from "./transfer";

type QrPaymentInput = { sourceAccountId: string; payload: string; amountMinor?: number };
type QrPaymentResponse = { state: "COMPLETED" | "PENDING" | "UNKNOWN_PENDING_RECONCILIATION" | "REJECTED"; transfer_id?: string; journal_id?: string; event_id?: string; amount_minor?: number; currency?: string; reference?: string };
const stateLabels: Record<TransferReadModel["state"], string> = { COMPLETED: "Completada (transferencia local)" };
const qrStateCopy: Record<QrPaymentResponse["state"], { title: string; detail: string }> = {
  COMPLETED: { title: "Pago local completado", detail: "El banco informa un journal local. Esto no afirma liquidación interbancaria." },
  PENDING: { title: "Pago interbancario pendiente", detail: "El pago sigue pendiente. Una respuesta HTTP no confirma liquidación ni crédito al destinatario." },
  UNKNOWN_PENDING_RECONCILIATION: { title: "Resultado final desconocido", detail: "No vuelva a pagar. Conserve la clave y reintente la misma solicitud para reconciliar." },
  REJECTED: { title: "Pago rechazado", detail: "El banco informó un rechazo terminal. Puede corregir los datos e iniciar otra solicitud." },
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
  const [transferNextCursor, setTransferNextCursor] = useState<string | null>(null);
  const [transferError, setTransferError] = useState<string | null>(null);
  const [transferNotice, setTransferNotice] = useState<string | null>(null);
  const [transferLoading, setTransferLoading] = useState(false);
  const [transferDestination, setTransferDestination] = useState("");
  const [transferAmount, setTransferAmount] = useState("");
  const [pendingTransfer, setPendingTransfer] = useState<TransferInput | null>(null);
  const [pendingTransferKey, setPendingTransferKey] = useState<string | null>(null);
  const [qrPayload, setQrPayload] = useState("");
  const [qrAmount, setQrAmount] = useState("");
  const [qrVerified, setQrVerified] = useState<Record<string, unknown> | null>(null);
  const [qrPayment, setQrPayment] = useState<QrPaymentResponse | null>(null);
  const [qrPaymentInput, setQrPaymentInput] = useState<QrPaymentInput | null>(null);
  const [qrPaymentKey, setQrPaymentKey] = useState<string | null>(null);
  const [qrError, setQrError] = useState<string | null>(null);
  const [qrLoading, setQrLoading] = useState(false);
  const loadGeneration = useRef(0);

  async function loadAccount(accountId: string, token: string, append = false, cursor: string | null = null) {
    const requestId = append ? loadGeneration.current : ++loadGeneration.current;
    const api = createAccountClient("/api", token);
    if (append) setMoreLoading(true); else {
      setLoading(true);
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
      if (requestId === loadGeneration.current) { setLoading(false); setMoreLoading(false); }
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
    setTransfers(null);
    setTransferNextCursor(null);
    setTransferError(null);
    setTransferNotice(null);
    setTransferDestination("");
    setTransferAmount("");
    setPendingTransfer(null);
    setPendingTransferKey(null);
    setQrPayload(""); setQrAmount(""); setQrVerified(null); setQrPayment(null); setQrPaymentInput(null); setQrPaymentKey(null); setQrError(null);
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
    setTransfers(null);
    setTransferNextCursor(null);
    setTransferError(null);
    setTransferNotice(null);
    setTransferDestination("");
    setTransferAmount("");
    setPendingTransfer(null);
    setPendingTransferKey(null);
    setQrPayload(""); setQrAmount(""); setQrVerified(null); setQrPayment(null); setQrPaymentInput(null); setQrPaymentKey(null); setQrError(null);
  }

  async function verifyQr() {
    setQrError(null); setQrPayment(null); setQrVerified(null);
    try { setQrVerified(await createQrPaymentApi("/api", activeToken).verify(qrPayload)); }
    catch (reason) { setQrError(reason instanceof Error ? reason.message : "No se pudo validar el QR"); }
  }

  async function sendQrPayment(input: QrPaymentInput, key: string) {
    setQrLoading(true); setQrError(null);
    try {
      const result = await createQrPaymentApi("/api", activeToken).pay(input, key) as QrPaymentResponse;
      const states = ["COMPLETED", "PENDING", "UNKNOWN_PENDING_RECONCILIATION", "REJECTED"] as const;
      if (!result || !states.includes(result.state)) {
        setQrPayment({ state: "UNKNOWN_PENDING_RECONCILIATION" });
        setQrError("La respuesta del banco no informó un estado de pago válido");
        return;
      }
      setQrPayment(result);
      if (result.state === "COMPLETED" || result.state === "REJECTED") { setQrPaymentInput(null); setQrPaymentKey(null); }
      if (result.state === "COMPLETED") { await loadAccount(input.sourceAccountId, activeToken); }
    } catch (reason) {
      if (reason instanceof QrPaymentApiError) {
        if (reason.status >= 500) setQrPayment({ state: "UNKNOWN_PENDING_RECONCILIATION" });
      } else setQrPayment({ state: "UNKNOWN_PENDING_RECONCILIATION" });
      setQrError(reason instanceof Error ? reason.message : "No se pudo confirmar el pago QR");
    } finally { setQrLoading(false); }
  }

  async function submitQrPayment(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const amount = qrAmount.trim() ? Number(qrAmount) : undefined;
    const amountMinor = amount === undefined ? undefined : Math.round(amount * 100);
    const validAmountMinor = amountMinor ?? 0;
    if (!selectedAccountId || !qrPayload.trim() || (amount !== undefined && (!Number.isFinite(amount) || amount <= 0 || !Number.isSafeInteger(validAmountMinor) || Math.abs(amount * 100 - validAmountMinor) > 1e-6))) { setQrError("Pegue un QR y, si es estático, un importe positivo con hasta dos decimales."); return; }
    const input: QrPaymentInput = { sourceAccountId: selectedAccountId, payload: qrPayload, ...(amountMinor === undefined ? {} : { amountMinor }) };
    const key = qrPaymentKey ?? createQrPaymentIdempotencyKey();
    setQrPayment(null); setQrError(null); setQrPaymentInput(input); setQrPaymentKey(key); await sendQrPayment(input, key);
  }

  async function retryQrPayment() { if (qrPaymentInput && qrPaymentKey) await sendQrPayment(qrPaymentInput, qrPaymentKey); }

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
      if (reason instanceof TransferApiError && reason.status < 500) { setPendingTransfer(null); setPendingTransferKey(null); }
      setTransferError(reason instanceof Error ? reason.message : "No se pudo confirmar la transferencia");
    } finally { setTransferLoading(false); }
  }

  async function submitTransfer(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const amount = Number(transferAmount); const amountMinor = Math.round(amount * 100);
    if (!activeToken || !selectedAccountId || !transferDestination.trim() || !Number.isFinite(amount) || amount <= 0 || !Number.isSafeInteger(amountMinor) || Math.abs(amount * 100 - amountMinor) > 1e-6) {
      setTransferError("Ingresa una cuenta destino y un importe positivo con hasta dos decimales."); return;
    }
    const input: TransferInput = { sourceAccountId: selectedAccountId, destinationAccountId: transferDestination.trim(), amountMinor, currency: selectedAccount?.currency ?? "USD" };
    const key = globalThis.crypto.randomUUID(); setPendingTransfer(input); setPendingTransferKey(key); await sendTransfer(input, key);
  }

  async function retryPendingTransfer() { if (pendingTransfer && pendingTransferKey) await sendTransfer(pendingTransfer, pendingTransferKey); }

  async function loadMoreTransfers() {
    if (!activeToken || !selectedAccountId || !transferNextCursor) return;
    setTransferLoading(true); setTransferError(null);
    try { const page = await createTransferApi("/api", activeToken).read(selectedAccountId, { limit: 25, cursor: transferNextCursor }); setTransfers((current) => [...(current ?? []), ...page.data]); setTransferNextCursor(page.next_cursor); }
    catch (reason) { setTransferError(reason instanceof Error ? reason.message : "No se pudieron cargar más transferencias"); }
    finally { setTransferLoading(false); }
  }

  const selectedAccount = accounts.find((account) => account.account_id === selectedAccountId);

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
          <input id="customer-token" aria-label="Token sintético del cliente" type="password" autoComplete="off" value={customerToken} onChange={(event) => setCustomerToken(event.target.value)} disabled={pendingTransfer !== null || loading || transferLoading} />
          <button type="submit" disabled={loading || transferLoading || !customerToken.trim() || pendingTransfer !== null}>{loading ? "Consultando…" : "Consultar cuentas"}</button>
          {activeToken && <button type="button" className="secondary-button" onClick={clearCustomer} disabled={pendingTransfer !== null || loading || transferLoading}>Cerrar sesión</button>}
        </form>
        <p className="fixture-note">El token queda solo en memoria. Usa un access token de cliente sintético; los tokens administrativos no son válidos aquí.</p>
        {accountError && <p className="error" role="alert">{accountError}</p>}
        {accounts.length > 0 && <label className="account-picker">Cuenta
          <select aria-label="Cuenta" value={selectedAccountId} onChange={(event) => void loadAccount(event.target.value, activeToken)} disabled={pendingTransfer !== null || loading || transferLoading}>
            {accounts.map((account) => <option key={account.account_id} value={account.account_id}>{account.account_id} · {account.currency}</option>)}
          </select>
        </label>}
        {loading && <p role="status">Cargando saldo y movimientos…</p>}
        {selectedAccount && balance && <article className="balance-card"><div><p className="eyebrow">Saldo disponible</p><p className="amount">{formatAmount(balance.available_balance_minor, balance.currency)}</p></div><div><p className="eyebrow">Saldo contable</p><p className="amount">{formatAmount(balance.balance_minor, balance.currency)}</p></div><p>Cuenta {selectedAccount.account_id}</p></article>}
        {selectedAccount && <section className="movement-list" aria-labelledby="movement-heading"><h3 id="movement-heading">Movimientos</h3>{movements.length === 0 && !loading ? <p>No hay movimientos para esta cuenta.</p> : movements.map((movement) => <article className="movement-card" key={movement.id}><div><strong>{movement.direction === "CREDIT" ? "Crédito" : "Débito"}</strong><time>{movement.created_at}</time></div><span>{formatAmount(movement.amount_minor, movement.currency)}</span></article>)}{nextCursor && <button type="button" disabled={moreLoading} onClick={() => void loadAccount(selectedAccountId, activeToken, true, nextCursor)}>{moreLoading ? "Cargando…" : "Ver más movimientos"}</button>}</section>}
      </section>

      <p className="fixture-note">La interfaz consulta APIs del banco y no accede a bases de datos.</p>
      <section className="qr-shell" aria-labelledby="qr-heading">
        <div className="section-heading"><div><p className="eyebrow">Nuevo pago</p><h2 id="qr-heading">Pagar con QR</h2><p className="intro">Pegue el payload, revise los datos y confirme. Una respuesta HTTP no prueba settlement interbancario.</p></div><span className="current-state">3 pasos</span></div>
        {!activeToken || !selectedAccount ? <p className="state-note">Ingrese un token de cliente y seleccione una cuenta de origen para pagar.</p> : <form className="qr-form" onSubmit={submitQrPayment}>
          <div className="qr-step"><span className="qr-num">1</span><div><h3>Elija la cuenta de origen</h3><p className="state-note">Se usa su sesión customer-scoped; el token queda en memoria y no se muestra.</p><p className="micro">{selectedAccount.account_id} · {selectedAccount.currency} · disponible {formatAmount(balance?.available_balance_minor ?? 0, selectedAccount.currency)}</p></div></div>
          <div className="qr-step"><span className="qr-num">2</span><div><h3>Ingrese el QR</h3><label className="qr-field">Payload del QR<textarea value={qrPayload} onChange={(event) => { setQrPayload(event.target.value); setQrVerified(null); }} placeholder="Pegue el payload del QR" disabled={qrLoading || qrPaymentInput !== null} required /></label><div className="qr-row"><label className="qr-field">Importe USD (solo QR estático)<input inputMode="decimal" value={qrAmount} onChange={(event) => setQrAmount(event.target.value)} placeholder="Ej.: 12.50" disabled={qrLoading || qrPaymentInput !== null} /></label><button className="secondary-button" type="button" onClick={() => void verifyQr()} disabled={qrLoading || !qrPayload.trim()}>Validar QR</button></div>{qrVerified && <div className="qr-summary"><strong>QR validado</strong><span>Destino: {String(qrVerified.destination_participant_id ?? "se informa al pagar")}</span><span>Importe: {qrVerified.amount_minor ? formatAmount(Number(qrVerified.amount_minor), String(qrVerified.currency ?? "USD")) : "se toma del formulario"}</span></div>}</div></div>
          <div className="qr-step"><span className="qr-num">3</span><div><h3>Confirme antes de pagar</h3><div className="qr-actions"><button className="qr-primary" type="submit" disabled={qrLoading || qrPaymentInput !== null || !qrPayload.trim()}>{qrLoading ? "Enviando…" : "Pagar QR"}</button><button className="secondary-button" type="button" onClick={() => { setQrPayload(""); setQrAmount(""); setQrVerified(null); setQrPayment(null); setQrPaymentInput(null); setQrPaymentKey(null); setQrError(null); }} disabled={qrLoading}>Limpiar</button></div></div></div>
        </form>}
        {qrError && <div><p className="error" role="alert">{qrError}</p>{qrPaymentInput && qrPaymentKey && !qrPayment && <button className="secondary-button" type="button" onClick={() => void retryQrPayment()} disabled={qrLoading}>Reintentar con la misma clave</button>}</div>}
        {qrPayment && <div className={`qr-status ${qrPayment.state === "UNKNOWN_PENDING_RECONCILIATION" || qrPayment.state === "REJECTED" ? "qr-status-alert" : ""}`} role="status"><span className="eyebrow">{qrPayment.state}</span><h3>{qrStateCopy[qrPayment.state].title}</h3><p>{qrStateCopy[qrPayment.state].detail}</p>{qrPayment.transfer_id && <p className="micro">Transferencia: {qrPayment.transfer_id}</p>}{qrPayment.journal_id && <p className="micro">Journal: {qrPayment.journal_id}</p>}{(qrPayment.state === "PENDING" || qrPayment.state === "UNKNOWN_PENDING_RECONCILIATION") && qrPaymentInput && qrPaymentKey && <button className="secondary-button" type="button" onClick={() => void retryQrPayment()} disabled={qrLoading}>Reintentar con la misma clave</button>}</div>}
      </section>
      <section aria-labelledby="transfers-heading">
        <div className="section-heading"><div><p className="eyebrow">Historial customer-scoped</p><h2 id="transfers-heading">Transferencias de esta cuenta</h2></div><span>{transfers?.length ?? 0} visibles</span></div>
        {activeToken && selectedAccount && <form className="customer-form" onSubmit={submitTransfer}>
          <label htmlFor="transfer-destination">Cuenta destino del mismo cliente</label>
          <input id="transfer-destination" value={transferDestination} onChange={(event) => setTransferDestination(event.target.value)} disabled={transferLoading || pendingTransfer !== null} required />
          <label htmlFor="transfer-amount">Importe USD</label>
          <input id="transfer-amount" type="number" min="0.01" step="0.01" value={transferAmount} onChange={(event) => setTransferAmount(event.target.value)} disabled={transferLoading || pendingTransfer !== null} required />
          <button type="submit" disabled={transferLoading || pendingTransfer !== null}>Enviar transferencia</button>
        </form>}
        {pendingTransfer && pendingTransferKey && <p className="fixture-note" role="status">Resultado incierto: reintenta exactamente la misma solicitud para reutilizar la clave de idempotencia. <button type="button" disabled={transferLoading} onClick={() => void retryPendingTransfer()}>Reintentar misma solicitud</button></p>}
        {transferNotice && <p className="fixture-note" role="status">{transferNotice}</p>}
        {transferError && <p className="error" role="alert">{transferError}</p>}
        {transferLoading ? <p role="status">Cargando transferencias…</p> : transfers === null && !transferError ? <p role="status">Ingresa un token sintético de cliente para consultar el historial.</p> : transfers?.length === 0 && !transferError ? <p>No hay transferencias para esta cuenta autenticada.</p> : transfers?.map((transfer) => <article className="transfer-card" key={transfer.transaction_id}><h3>{formatAmount(transfer.amount_minor, transfer.currency)}</h3><strong>{stateLabels[transfer.state]} · {transfer.direction === "DEBIT" ? "Salida" : "Entrada"}</strong><p>{transfer.source_account_id} → {transfer.destination_account_id}</p><dl className="metadata-grid"><div><dt>ID de transacción</dt><dd>{transfer.transaction_id}</dd></div><div><dt>Journal</dt><dd>{transfer.journal_id}</dd></div><div><dt>Creada</dt><dd>{transfer.created_at}</dd></div></dl></article>)}
        {transferNextCursor && <button type="button" disabled={transferLoading} onClick={() => void loadMoreTransfers()}>{transferLoading ? "Cargando…" : "Ver más transferencias"}</button>}
      </section>
    </main>
  );
}

export default App;
