"use client";

import { useEffect, useRef, useState, type FormEvent } from "react";
import { activeCustomerAccessToken, customerSession } from "./customer-session";
import { COSTA_PARTICIPANT_ID } from "./transfers";
import { classifyQrPaymentError, createQrPaymentIdempotencyKey } from "./qr-payment-client.mjs";
import { createWalletClient, type WalletAccount, type WalletMovement, type WalletPage, type WalletQrPaymentResult, type WalletQrPreview, type WalletTransfer, type WalletTransferInput } from "./wallet-client.mjs";

type QrPaymentInput = { sourceAccountId: string; payload: string; amountMinor?: number };

function formatMinor(amount: number, currency: string) {
  return new Intl.NumberFormat("es-EC", { style: "currency", currency }).format(amount / 100);
}

export default function Home() {
  const [activeToken, setActiveToken] = useState("");
  const [accounts, setAccounts] = useState<WalletAccount[]>([]);
  const [selectedAccountId, setSelectedAccountId] = useState("");
  const [balance, setBalance] = useState<WalletAccount | null>(null);
  const [accountLoading, setAccountLoading] = useState(false);
  const [accountError, setAccountError] = useState<string | null>(null);
  const [movements, setMovements] = useState<WalletMovement[]>([]);
  const [movementCursor, setMovementCursor] = useState<string | null>(null);
  const [movementLoading, setMovementLoading] = useState(false);
  const [transfers, setTransfers] = useState<WalletTransfer[]>([]);
  const [transferCursor, setTransferCursor] = useState<string | null>(null);
  const [transferLoading, setTransferLoading] = useState(false);
  const [transferPageLoading, setTransferPageLoading] = useState(false);
  const [transferError, setTransferError] = useState<string | null>(null);
  const [transferDestination, setTransferDestination] = useState("");
  const [transferAmount, setTransferAmount] = useState("");
  const [pendingTransfer, setPendingTransfer] = useState<WalletTransferInput | null>(null);
  const [pendingTransferKey, setPendingTransferKey] = useState<string | null>(null);
  const [transferNotice, setTransferNotice] = useState<string | null>(null);
  const [qrPayload, setQrPayload] = useState("");
  const [qrAmount, setQrAmount] = useState("");
  const [qrPayment, setQrPayment] = useState<WalletQrPaymentResult | null>(null);
  const [qrPreview, setQrPreview] = useState<WalletQrPreview | null>(null);
  const [qrPending, setQrPending] = useState<QrPaymentInput | null>(null);
  const [qrKey, setQrKey] = useState<string | null>(null);
  const [qrLoading, setQrLoading] = useState(false);
  const [qrError, setQrError] = useState<string | null>(null);
  const loadGeneration = useRef(0);
  const sessionGeneration = useRef(0);
  const previewGeneration = useRef(0);

  function invalidateQrPreview() {
    previewGeneration.current++;
    setQrPreview(null);
  }

  async function loadAccount(accountId: string, token = activeToken) {
    if (!accountId || !token) return;
    const requestId = ++loadGeneration.current;
    setMovementLoading(false);
    setTransferPageLoading(false);
    if (accountId !== selectedAccountId) {
      invalidateQrPreview();
      setBalance(null);
      setMovements([]); setMovementCursor(null); setTransfers([]); setTransferCursor(null); setTransferError(null);
    }
    setAccountLoading(true); setAccountError(null);
    try {
      const api = createWalletClient("/api", token);
      const [account, movementPage] = await Promise.all([api.getBalance(accountId), api.getMovements(accountId, { limit: 25 })]);
      if (requestId !== loadGeneration.current) return;
      setSelectedAccountId(accountId); setBalance(account);
      setMovements(movementPage.data); setMovementCursor(movementPage.next_cursor);
      try {
        const transferPage = await api.getTransfers(accountId, { limit: 25 });
        if (requestId !== loadGeneration.current) return;
        setTransfers(transferPage.data); setTransferCursor(transferPage.next_cursor); setTransferError(null);
      } catch (reason) {
        if (requestId === loadGeneration.current) setTransferError(reason instanceof Error ? reason.message : "No se pudo cargar el historial de transferencias");
      }
    } catch (reason) { if (requestId === loadGeneration.current) setAccountError(reason instanceof Error ? reason.message : "No se pudieron consultar los datos de la cuenta"); }
    finally { if (requestId === loadGeneration.current) setAccountLoading(false); }
  }

  async function connectCustomer(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    await customerSession().signinRedirect();
  }

  async function loadCustomerSession() {
    const requestId = ++sessionGeneration.current;
    const token = await activeCustomerAccessToken();
    if (requestId !== sessionGeneration.current || !token) return;
    loadGeneration.current++;
    invalidateQrPreview();
    setMovementLoading(false);
    setTransferPageLoading(false);
    setAccountLoading(true);
    setAccountError(null);
    setAccounts([]);
    setSelectedAccountId("");
    setBalance(null);
    setMovements([]); setMovementCursor(null); setTransfers([]); setTransferCursor(null); setTransferError(null); setTransferNotice(null);
    setQrPayload("");
    setQrAmount("");
    setQrPayment(null);
    setQrPending(null);
    setQrKey(null);
    setQrError(null);
    try {
      const { accounts: ownedAccounts } = await createWalletClient("/api", token).listAccounts();
      if (requestId !== sessionGeneration.current) return;
      setActiveToken(token);
      setAccounts(ownedAccounts);
      if (ownedAccounts.length > 0) await loadAccount(ownedAccounts[0].account_id, token);
    } catch (reason) {
      if (requestId === sessionGeneration.current) setAccountError(reason instanceof Error ? reason.message : "No se pudo consultar la cuenta");
    } finally {
      if (requestId === sessionGeneration.current) setAccountLoading(false);
    }
  }

  function clearCustomer() {
    void customerSession().removeUser();
    sessionGeneration.current++;
    loadGeneration.current++;
    setActiveToken("");
    setAccountLoading(false); setQrLoading(false);
    setAccounts([]);
    setSelectedAccountId("");
    setBalance(null);
    setMovements([]); setMovementCursor(null); setTransfers([]); setTransferCursor(null); setTransferError(null); setTransferNotice(null);
    setTransferDestination(""); setTransferAmount(""); setPendingTransfer(null); setPendingTransferKey(null);
    setAccountError(null);
    invalidateQrPreview();
    setMovementLoading(false);
    setTransferPageLoading(false);
    setQrPayload("");
    setQrAmount("");
    setQrPayment(null);
    setQrPending(null);
    setQrKey(null);
    setQrError(null);
  }

  async function sendQrPayment(input: QrPaymentInput, key: string) {
    setQrLoading(true);
    setQrError(null);
    let result: WalletQrPaymentResult;
    try {
      result = await createWalletClient("/api", activeToken).payQr(input, key);
    } catch (reason) {
      const unconfirmedState = classifyQrPaymentError(reason);
      setQrPayment(null);
      setQrPending(unconfirmedState ? input : null);
      setQrKey(unconfirmedState ? key : null);
      setQrError(reason instanceof Error ? reason.message : "No se pudo procesar el pago QR");
      setQrLoading(false);
      return;
    }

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
    if (result.state === "COMPLETED") {
      try {
        const refreshed = await createWalletClient("/api", activeToken).listAccounts();
        setAccounts(refreshed.accounts);
        await loadAccount(input.sourceAccountId, activeToken);
      } catch (reason) {
        setAccountError(reason instanceof Error ? reason.message : "No se pudieron actualizar las cuentas");
      }
    }
    setQrLoading(false);
  }

  async function submitQrPayment(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const rawAmount = qrAmount.trim();
    const amount = rawAmount === "" ? undefined : Number(rawAmount);
    const amountMinor = amount === undefined ? undefined : Math.round(amount * 100);
    if (accountLoading || !activeToken || !selectedAccountId || !qrPayload.trim() || !qrPreview || (amount !== undefined && (amountMinor === undefined || !Number.isFinite(amount) || amount <= 0 || !Number.isSafeInteger(amountMinor) || Math.abs(amount * 100 - amountMinor) > 1e-6))) {
      setQrError("Ingresa un payload QR y un importe positivo con hasta dos decimales.");
      return;
    }
    if (qrPreview.kind === "DYNAMIC" && qrPreview.amountMinor == null) { setQrError("El banco no devolvió un importe verificable para este QR dinámico."); return; }
    if (qrPreview.kind === "STATIC" && amountMinor === undefined) { setQrError("Ingresa el importe positivo indicado para este QR estático."); return; }
    const input: QrPaymentInput = { sourceAccountId: selectedAccountId, payload: qrPayload.trim(), ...(qrPreview.kind === "DYNAMIC" ? { amountMinor: qrPreview.amountMinor! } : { amountMinor }) };
    await sendQrPayment(input, createQrPaymentIdempotencyKey());
  }

  async function previewQr() {
    if (accountLoading || !activeToken || !qrPayload.trim()) return;
    const requestId = ++previewGeneration.current;
    setQrError(null); setQrPreview(null); setQrPayment(null);
    try {
      const preview = await createWalletClient("/api", activeToken).previewQr(qrPayload);
      if (requestId === previewGeneration.current) setQrPreview(preview);
    } catch (reason) {
      if (requestId === previewGeneration.current) setQrError(reason instanceof Error ? reason.message : "No se pudo verificar el QR con el banco");
    }
  }

  async function retryQrPayment() {
    if (qrPending && qrKey) await sendQrPayment(qrPending, qrKey);
  }

  async function sendTransfer(input: WalletTransferInput, key: string) {
    setTransferLoading(true); setTransferError(null); setTransferNotice(null);
    try { const result = await createWalletClient("/api", activeToken).createTransfer(input, key); setTransferNotice(`Transferencia local completada: ${result.transaction_id}`); setPendingTransfer(null); setPendingTransferKey(null); setTransferDestination(""); setTransferAmount(""); await loadAccount(input.sourceAccountId, activeToken); }
    catch (reason) { setTransferError(reason instanceof Error ? reason.message : "No se pudo confirmar la transferencia"); }
    finally { setTransferLoading(false); }
  }
  async function submitTransfer(event: FormEvent<HTMLFormElement>) {
    event.preventDefault(); const amount = Number(transferAmount); const amountMinor = Math.round(amount * 100);
    if (!selectedAccountId || !transferDestination.trim() || !Number.isFinite(amount) || amount <= 0 || !Number.isSafeInteger(amountMinor) || Math.abs(amount * 100 - amountMinor) > 1e-6) { setTransferError("Ingresa una cuenta destino y un importe positivo con hasta dos decimales."); return; }
    const input = { sourceAccountId: selectedAccountId, destinationAccountId: transferDestination.trim(), amountMinor, currency: "USD" as const };
    const key = globalThis.crypto.randomUUID(); setPendingTransfer(input); setPendingTransferKey(key); await sendTransfer(input, key);
  }
  async function loadMoreMovements() {
    if (!movementCursor || movementLoading || accountLoading) return;
    const requestId = loadGeneration.current;
    setMovementLoading(true);
    try {
      const page = await createWalletClient("/api", activeToken).getMovements(selectedAccountId, { limit: 25, cursor: movementCursor });
      if (requestId !== loadGeneration.current) return;
      setMovements((current) => [...current, ...page.data]);
      setMovementCursor(page.next_cursor);
    } catch (e) {
      if (requestId === loadGeneration.current) setAccountError(e instanceof Error ? e.message : "No se pudieron cargar más movimientos");
    } finally {
      if (requestId === loadGeneration.current) setMovementLoading(false);
    }
  }

  async function loadMoreTransfers() {
    if (!transferCursor || transferPageLoading || accountLoading) return;
    const requestId = loadGeneration.current;
    setTransferPageLoading(true);
    try {
      const page = await createWalletClient("/api", activeToken).getTransfers(selectedAccountId, { limit: 25, cursor: transferCursor });
      if (requestId !== loadGeneration.current) return;
      setTransfers((current) => [...current, ...page.data]);
      setTransferCursor(page.next_cursor);
    } catch (e) {
      if (requestId === loadGeneration.current) setTransferError(e instanceof Error ? e.message : "No se pudieron cargar más transferencias");
    } finally {
      if (requestId === loadGeneration.current) setTransferPageLoading(false);
    }
  }

  useEffect(() => {
    if (location.hostname === "127.0.0.1") {
      const canonicalUrl = new URL(location.href);
      canonicalUrl.hostname = "localhost";
      location.replace(canonicalUrl.href);
      return;
    }

    let live = true;
    const initialize = async () => {
      try {
        if (location.pathname === "/oidc/callback") { await customerSession().signinRedirectCallback(); location.replace("/"); return; }
        if (live) await loadCustomerSession();
      } catch { if (live) setAccountError("No se pudo completar el inicio de sesión."); }
    };
    void initialize();
    const timer = window.setInterval(() => { void activeCustomerAccessToken().then((token) => { if (live && !token && activeToken) clearCustomer(); }); }, 5000);
    return () => { live = false; window.clearInterval(timer); };
  }, [activeToken]);

  const selectedAccount = accounts.find((account) => account.account_id === selectedAccountId);

  return <main className="shell">
    <header className="page-header"><div><p className="brand">CholoPay Network / Costa</p><h1>Banco Costa</h1><p className="intro">Cuentas y movimientos consultados desde la API bancaria del participante.</p></div><span className="scope-pill">{COSTA_PARTICIPANT_ID}</span></header>
    <section aria-labelledby="accounts-heading">
      <div className="section-heading"><h2 id="accounts-heading">Cuentas y saldo</h2><span>Solo cuentas devueltas por la API wallet autenticada</span></div>
      <form className="customer-form" onSubmit={connectCustomer}>
        <button type="submit" disabled={accountLoading}>{activeToken ? "Actualizar sesión" : "Iniciar sesión"}</button>
        {activeToken && <button type="button" className="secondary-button" onClick={clearCustomer}>Cerrar sesión</button>}
      </form>
      <p className="notice">La sesión de cliente se obtiene mediante el proveedor de identidad; no se solicitan ni almacenan tokens manualmente.</p>
      {accountError && <p className="error" role="alert">{accountError}</p>}
      {accounts.length > 0 && <label className="account-picker">Cuenta
        <select aria-label="Cuenta de origen" value={selectedAccountId} onChange={(event) => loadAccount(event.target.value)} disabled={accountLoading}>
          {accounts.map((account) => <option key={account.account_id} value={account.account_id}>{account.account_id} · {account.currency}</option>)}
        </select>
      </label>}
      {accountLoading && <p role="status">Cargando saldo y movimientos…</p>}
      {selectedAccount && balance && <article className="balance-card"><div><p className="label">Saldo disponible</p><p className="amount">{formatMinor(balance.available_balance_minor, balance.currency)}</p></div><div><p className="label">Saldo contable</p><p className="amount">{formatMinor(balance.balance_minor, balance.currency)}</p></div><p className="account-id">Cuenta {selectedAccount.account_id}</p></article>}
      {selectedAccount && <div className="movements-panel"><h3>Movimientos</h3>{movements.length === 0 ? <p>No hay movimientos para esta cuenta.</p> : movements.map((movement) => <article className="movement-row" key={movement.id}><div><strong>{movement.direction === "CREDIT" ? "Crédito" : "Débito"}</strong><span>{movement.created_at}</span></div><span>{formatMinor(movement.amount_minor, movement.currency)}</span></article>)}{movementCursor && <button type="button" disabled={accountLoading || movementLoading} onClick={() => void loadMoreMovements()}>{movementLoading ? "Cargando…" : "Ver más movimientos"}</button>}</div>}
    </section>
    <section aria-labelledby="qr-heading" className="qr-panel">
      <div className="section-heading"><h2 id="qr-heading">Pagar con QR</h2><span>Solicitud protegida por tu sesión de cliente</span></div>
      <p className="notice">Pega el payload CholoKey para obtener una vista previa autoritativa del banco. El token permanece en memoria; una respuesta HTTP no prueba liquidación interbancaria.</p>
      <form className="qr-form" onSubmit={submitQrPayment}>
        <label htmlFor="qr-payload">Payload del QR<textarea id="qr-payload" value={qrPayload} onChange={(event) => { setQrPayload(event.target.value); invalidateQrPreview(); setQrPayment(null); }} disabled={qrLoading || qrPending !== null} placeholder="Pega el payload del QR" /></label>
        <label htmlFor="qr-amount">Importe en USD (solo QR estático)<input id="qr-amount" inputMode="decimal" value={qrAmount} onChange={(event) => { setQrAmount(event.target.value); invalidateQrPreview(); }} disabled={qrLoading || qrPending !== null || qrPreview?.kind === "DYNAMIC"} placeholder="Ej.: 12.50" /></label>
        <div className="qr-actions"><button type="button" onClick={() => void previewQr()} disabled={accountLoading || !activeToken || !qrPayload.trim() || qrLoading || qrPending !== null}>Verificar QR</button><button type="submit" disabled={accountLoading || qrLoading || qrPending !== null || !activeToken || !selectedAccountId || !qrPreview}>{qrLoading ? "Enviando…" : "Pagar QR"}</button>{qrPending && qrKey && (qrError || qrPayment?.state === "UNKNOWN_PENDING_RECONCILIATION") && <button type="button" className="secondary-button" onClick={() => void retryQrPayment()} disabled={qrLoading}>Reintentar con la misma clave</button>}</div>
      </form>
      {qrPreview && <div className="qr-status" role="status"><strong>Vista previa verificada por el banco</strong><p>Banco: {qrPreview.owner}</p><p>Destinatario: {qrPreview.recipient}</p><p>Tipo: {qrPreview.kind}</p><p>Importe: {qrPreview.amountMinor == null ? "Lo ingresa el cliente" : formatMinor(qrPreview.amountMinor, qrPreview.currency ?? "USD")}</p>{qrPreview.reference && <p>Referencia: {qrPreview.reference}</p>}</div>}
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
      <div className="section-heading"><h2 id="transfers-heading">Transferencias de esta cuenta</h2><span>{transfers.length} visibles</span></div>
      {activeToken && selectedAccount && <form className="customer-form" onSubmit={submitTransfer}><label htmlFor="transfer-destination">Cuenta destino del mismo cliente</label><input id="transfer-destination" value={transferDestination} onChange={(event) => setTransferDestination(event.target.value)} disabled={transferLoading || pendingTransfer !== null} required /><label htmlFor="transfer-amount">Importe USD</label><input id="transfer-amount" type="number" min="0.01" step="0.01" value={transferAmount} onChange={(event) => setTransferAmount(event.target.value)} disabled={transferLoading || pendingTransfer !== null} required /><button type="submit" disabled={transferLoading || pendingTransfer !== null}>{transferLoading ? "Enviando…" : "Enviar transferencia"}</button></form>}
      {pendingTransfer && pendingTransferKey && <p className="notice" role="status">Resultado incierto: reintenta la misma solicitud con su clave de idempotencia. <button type="button" disabled={transferLoading} onClick={() => void sendTransfer(pendingTransfer, pendingTransferKey)}>Reintentar la misma solicitud</button></p>}
      {transferNotice && <p className="notice" role="status">{transferNotice}</p>}{transferError && <p className="error" role="alert">{transferError}</p>}
      {transfers.map((transfer) => <article className="transfer-card" key={transfer.transaction_id}><h3>{formatMinor(transfer.amount_minor, transfer.currency)}</h3><p>{transfer.direction === "DEBIT" ? "Salida" : "Entrada"}: {transfer.source_account_id} → {transfer.destination_account_id}</p><p>{transfer.state} · Journal {transfer.journal_id}</p></article>)}
      {transferCursor && <button type="button" disabled={accountLoading || transferPageLoading} onClick={() => void loadMoreTransfers()}>{transferPageLoading ? "Cargando…" : "Ver más transferencias"}</button>}
    </section>
    <p className="notice">La interfaz consulta APIs del banco; no accede a PostgreSQL ni modifica el ledger.</p>
  </main>;
}
