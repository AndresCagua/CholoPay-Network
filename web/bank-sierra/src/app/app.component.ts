import { ChangeDetectionStrategy, ChangeDetectorRef, Component, OnInit } from "@angular/core";
import { FormsModule } from "@angular/forms";
import { SIERRA_PARTICIPANT_ID, TransferApiError, createTransferApi } from "./transfer-read-model";
import type { TransferInput, TransferReadModel, TransferState } from "./transfer-read-model";
import { createAccountClient, type BankAccount, type Movement } from "./account-client.mjs";
import { DEFAULT_RECEIVER_TOKEN, ReceiverBalance, ReceiverJournal, SIERRA_RECEIVER_ACCOUNT_ID, createReceiverApi, journalsToCsv, normalizeReceiverJournals } from "./receiver-read-model";

const STATE_LABELS: Record<TransferState, string> = { COMPLETED: "Completada (transferencia local)" };

@Component({
  selector: "sierra-root", standalone: true, imports: [FormsModule], changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <main class="shell">
      <header class="hero"><div><p class="eyebrow">Vista de producto del receptor</p><h1>Banco Sierra</h1><p class="lede">Consulta autenticada de la cuenta receptora sintética</p></div><span class="access-badge">RECEIVER_READ_ONLY</span></header>
      <section class="notice" aria-label="Límite de acceso a datos"><strong>Cuenta autenticada</strong><span>Balance y journals visibles únicamente para la cuenta receptora autenticada. No es un ledger global ni dinero real.</span></section>

      <section aria-labelledby="receiver-heading"><div class="section-heading"><div><p class="eyebrow">Consulta autenticada</p><h2 id="receiver-heading">Cuenta y ledger receptor</h2></div><button type="button" (click)="loadReceiver()">Actualizar</button></div>
        <form class="auth-form" (submit)="$event.preventDefault(); connectCustomer()"><label>Token sintético de cliente <input [(ngModel)]="token" name="token" type="password" autocomplete="off" aria-label="Token sintético de cliente" [disabled]="receiverLoading || transferSending || pendingTransfer !== null"></label><button type="submit" [disabled]="receiverLoading || transferSending || pendingTransfer !== null">Consultar cuentas</button></form>
        @if (accounts.length > 0) { <label class="account-picker">Cuenta <select [(ngModel)]="accountId" name="accountId" aria-label="Cuenta autenticada" (ngModelChange)="loadReceiver()" [disabled]="receiverLoading || transferSending || pendingTransfer !== null">@for (account of accounts; track account.account_id) { <option [value]="account.account_id">{{ account.account_id }} · {{ account.currency }}</option> }</select></label> }
        @if (receiverLoading) { <p class="empty" role="status">Cargando cuenta, saldo y movimientos…</p> }
        @if (receiverError) { <p class="empty" role="alert">{{ receiverError }}</p> }
        @if (balance) { <article class="balance-card"><div><p class="eyebrow">Saldo disponible</p><p class="balance">{{ formatAmount(balance.available_balance_minor, balance.currency) }}</p></div><dl class="metadata"><div><dt>ID de cuenta</dt><dd>{{ balance.account_id }}</dd></div><div><dt>Saldo contable</dt><dd>{{ formatAmount(balance.balance_minor, balance.currency) }}</dd></div><div><dt>Moneda</dt><dd>{{ balance.currency }}</dd></div><div><dt>Journals consultados</dt><dd>{{ journals.length }}</dd></div></dl></article> }
        <section aria-labelledby="movements-heading"><div class="section-heading journal-heading"><h3 id="movements-heading">Movimientos</h3></div>@for (movement of movements; track movement.id) { <article class="journal-card"><div class="card-topline"><div><strong>{{ movement.direction === "CREDIT" ? "Crédito" : "Débito" }}</strong><p class="transfer-id">{{ movement.created_at }}</p></div><span class="amount">{{ formatAmount(movement.amount_minor, movement.currency) }}</span></div></article> } @empty { @if (!receiverLoading && !receiverError && accounts.length > 0) { <p class="empty">No hay movimientos para esta cuenta autenticada.</p> } }@if (nextMovementCursor) { <button type="button" [disabled]="moreMovementsLoading" (click)="loadMoreMovements()">{{ moreMovementsLoading ? "Cargando…" : "Ver más movimientos" }}</button> }</section>
        <div class="section-heading journal-heading"><h3>Journals receptores</h3><button type="button" [disabled]="receiverLoading || !journals.length" (click)="downloadCsv()">Descargar CSV completo de esta cuenta</button></div>
        @for (journal of journals; track journal.journal_id) { <article class="journal-card"><div class="card-topline"><div><p class="transfer-id">{{ journal.journal_id }}</p><strong>{{ journal.transaction_id }}</strong></div><span class="count">{{ journal.created_at }}</span></div><dl class="metadata"><div><dt>Idempotencia</dt><dd>{{ journal.idempotency_key }}</dd></div><div><dt>Correlación</dt><dd>{{ journal.correlation_id }}</dd></div><div><dt>Cuenta</dt><dd>{{ journal.entries[0]?.account_id }}</dd></div><div><dt>Importe / dirección</dt><dd>{{ formatAmount(journal.entries[0]?.amount_minor ?? 0, journal.entries[0]?.currency ?? "USD") }} · {{ journal.entries[0]?.direction }}</dd></div></dl></article> } @empty { @if (!receiverLoading && !receiverError) { <p class="empty">No hay journals para esta cuenta autenticada.</p> } }
      </section>

      <section aria-labelledby="transfers-heading">
        <div class="section-heading"><div><p class="eyebrow">Historial customer-scoped</p><h2 id="transfers-heading">Transferencias de esta cuenta</h2></div><span class="count">{{ transfers.length }} visibles</span></div>
        @if (accounts.length > 0) { <form class="auth-form" (submit)="$event.preventDefault(); submitTransfer()">
          <label>Cuenta destino del mismo cliente <input [(ngModel)]="transferDestinationAccountId" name="transferDestinationAccountId" autocomplete="off" required [disabled]="transferSending || pendingTransfer !== null"></label>
          <label>Importe USD <input [(ngModel)]="transferAmount" name="transferAmount" type="number" min="0.01" step="0.01" required [disabled]="transferSending || pendingTransfer !== null"></label>
          <button type="submit" [disabled]="transferSending || pendingTransfer !== null">Enviar transferencia</button>
        </form> }
        @if (pendingTransfer && pendingTransferKey) { <section class="notice" role="status"><strong>Resultado incierto.</strong><span>Reintenta exactamente la misma solicitud para reutilizar la clave de idempotencia.</span><button type="button" [disabled]="transferSending" (click)="retryPendingTransfer()">Reintentar misma solicitud</button></section> }
        @if (transferNotice) { <p class="notice" role="status">{{ transferNotice }}</p> }
        @if (transferError) { <p class="empty" role="alert">{{ transferError }}</p> }
        @for (transfer of transfers; track transfer.transaction_id) { <article class="transfer-card" [attr.aria-label]="'Transferencia ' + transfer.transaction_id"><div class="card-topline"><div><p class="transfer-id">{{ transfer.transaction_id }}</p><p class="amount">{{ formatAmount(transfer.amount_minor, transfer.currency) }}</p></div><span class="state state-completed">{{ stateLabel(transfer.state) }}</span></div><dl class="route"><div><dt>Origen</dt><dd>{{ transfer.source_account_id }}</dd></div><div class="arrow" aria-hidden="true">→</div><div><dt>Destino</dt><dd>{{ transfer.destination_account_id }}</dd></div></dl><dl class="metadata"><div><dt>Dirección de la cuenta</dt><dd>{{ transfer.direction === 'DEBIT' ? 'Salida' : 'Entrada' }}</dd></div><div><dt>Journal</dt><dd>{{ transfer.journal_id }}</dd></div><div><dt>Creada</dt><dd>{{ transfer.created_at }}</dd></div></dl></article> } @empty { @if (!receiverLoading && !receiverError && !transferError) { <p class="empty">No hay transferencias para esta cuenta autenticada.</p> } }
        @if (nextTransferCursor) { <button type="button" [disabled]="transferSending" (click)="loadMoreTransfers()">Ver más transferencias</button> }
      </section>
    </main>
  `,
  styles: `
    :host { display:block; min-height:100vh; color:#17252b; background:#f5f7f6; font-family:Inter,ui-sans-serif,system-ui,sans-serif } .shell{max-width:980px;margin:0 auto;padding:3.5rem 1.5rem 5rem}.hero,.section-heading,.card-topline{display:flex;align-items:flex-start;justify-content:space-between;gap:1rem}.hero{margin-bottom:2rem}.eyebrow{margin:0 0 .5rem;color:#53746c;font-size:.75rem;font-weight:800;letter-spacing:.12em;text-transform:uppercase}h1,h2,h3,p{margin-top:0}h1{margin-bottom:.5rem;font-size:clamp(2rem,5vw,3.5rem);letter-spacing:-.05em}h2{margin-bottom:0;font-size:1.6rem;letter-spacing:-.03em}h3{margin:0}.lede{color:#647276}.access-badge,.count,.state{border-radius:999px;font-size:.72rem;font-weight:800;letter-spacing:.05em}.access-badge{padding:.55rem .75rem;color:#1d5d4e;background:#d9efe8}.notice{display:flex;flex-wrap:wrap;gap:.5rem 1rem;margin-bottom:3rem;padding:1rem 1.25rem;border-left:4px solid #319878;background:#fff;box-shadow:0 8px 24px #1d3e3510}.notice span{color:#647276}.section-heading{align-items:end;margin-bottom:1rem}.count{padding:.4rem .65rem;color:#53746c;background:#e5eeeb}button{border:0;border-radius:.5rem;padding:.65rem .85rem;color:#fff;background:#1d6b58;font-weight:700;cursor:pointer}button:disabled{opacity:.5;cursor:not-allowed}.auth-form{display:flex;flex-wrap:wrap;gap:1rem;margin-bottom:1rem}.auth-form label{display:grid;gap:.35rem;color:#53746c;font-size:.78rem;font-weight:700}.auth-form input{min-width:250px;padding:.65rem;border:1px solid #b8c9c3;border-radius:.4rem;font:inherit}.account-picker{display:grid;gap:.35rem;margin:1rem 0;color:#53746c;font-size:.78rem;font-weight:700}.account-picker select{min-width:250px;padding:.65rem;border:1px solid #b8c9c3;border-radius:.4rem;background:#fff;font:inherit}.movement-card{margin-bottom:.75rem;padding:1rem;border:1px solid #dbe5e1;border-radius:.75rem;background:#fff}.movement-card .card-topline{align-items:center}.movement-card .amount{font-size:1.15rem}.balance-card,.journal-card,.transfer-card{margin-bottom:1.25rem;padding:1.5rem;border:1px solid #dbe5e1;border-radius:1rem;background:#fff;box-shadow:0 10px 28px #1d3e350c}.balance-card{display:grid;grid-template-columns:1fr 2fr;gap:1rem;align-items:center}.balance{margin:0;font-size:2rem;font-weight:800}.journal-heading{margin-top:2rem}.transfer-id{margin-bottom:.5rem;color:#647276;font-family:ui-monospace,monospace;font-size:.78rem}.amount{margin-bottom:0;font-size:1.7rem;font-weight:800;letter-spacing:-.04em}.state{max-width:290px;padding:.65rem .8rem;color:#4d5f64;background:#edf1f0;text-align:right}.state-settled{color:#185d93;background:#e2f0fb}.state-completed{color:#1d6b4f;background:#dcf3e9}.route{display:grid;grid-template-columns:1fr auto 1fr;gap:1rem;align-items:end;margin:1.5rem 0;padding:1rem 0;border-top:1px solid #edf1f0;border-bottom:1px solid #edf1f0}.route dt,.metadata dt{margin-bottom:.3rem;color:#7a888b;font-size:.72rem;font-weight:700;text-transform:uppercase}.route dd,.metadata dd{margin:0;overflow-wrap:anywhere;font-family:ui-monospace,monospace;font-size:.82rem}.arrow{color:#319878;font-size:1.4rem}.metadata{display:grid;grid-template-columns:repeat(3,1fr);gap:1.1rem;margin:0}.empty{padding:2rem;border:1px dashed #b8c9c3;border-radius:1rem;color:#647276;text-align:center}@media(max-width:680px){.hero,.card-topline{flex-direction:column}.state{max-width:none;text-align:left}.metadata,.balance-card{grid-template-columns:1fr 1fr}}@media(max-width:420px){.shell{padding-inline:1rem}.metadata,.balance-card{grid-template-columns:1fr}.auth-form input{min-width:0;width:100%}}
  `,
})
export class AppComponent implements OnInit {
  readonly participantId = SIERRA_PARTICIPANT_ID; readonly defaultAccountId = SIERRA_RECEIVER_ACCOUNT_ID;
  accountId = SIERRA_RECEIVER_ACCOUNT_ID; token = DEFAULT_RECEIVER_TOKEN; accounts: BankAccount[] = []; balance: ReceiverBalance | null = null; movements: Movement[] = []; nextMovementCursor: string | null = null; moreMovementsLoading = false; journals: ReceiverJournal[] = []; receiverLoading = true; receiverError: string | null = null;
  transfers: TransferReadModel[] = []; nextTransferCursor: string | null = null; transferError: string | null = null; transferNotice: string | null = null;
  transferDestinationAccountId = ""; transferAmount = ""; transferSending = false; pendingTransfer: TransferInput | null = null; pendingTransferKey: string | null = null;
  private loadGeneration = 0;
  private readonly changeDetector: ChangeDetectorRef;
  constructor(changeDetector: ChangeDetectorRef) { this.changeDetector = changeDetector; }
  ngOnInit(): void { this.loadReceiver(); }
  connectCustomer(): void { this.transferDestinationAccountId = ""; this.transferAmount = ""; this.transferError = null; this.transferNotice = null; this.loadReceiver(); }
  async loadReceiver(): Promise<void> {
    const requestId = ++this.loadGeneration;
    const token = this.token.trim();
    this.receiverLoading = true; this.moreMovementsLoading = false; this.receiverError = null; this.balance = null; this.movements = []; this.nextMovementCursor = null; this.journals = []; this.transfers = []; this.nextTransferCursor = null; this.transferError = null;
    try {
      const accountApi = createAccountClient("/api", token);
      const { accounts } = await accountApi.listAccounts();
      if (requestId !== this.loadGeneration) return;
      this.accounts = accounts;
      if (accounts.length === 0) { this.accountId = ""; return; }
      if (!accounts.some((account) => account.account_id === this.accountId)) this.accountId = accounts[0].account_id;
      const receiverApi = createReceiverApi(this.accountId, token, "/api");
      const [balance, movementPage, journals] = await Promise.all([accountApi.getBalance(this.accountId), accountApi.getMovements(this.accountId, { limit: 25 }), receiverApi.readAllJournals()]);
      if (requestId !== this.loadGeneration) return;
      this.balance = balance; this.movements = movementPage.data; this.nextMovementCursor = movementPage.next_cursor;
      this.journals = normalizeReceiverJournals(journals);
      try { const transferPage = await createTransferApi("/api", token).read(this.accountId, { limit: 25 }); if (requestId !== this.loadGeneration) return; this.transfers = transferPage.data; this.nextTransferCursor = transferPage.next_cursor; }
      catch (reason) { if (requestId === this.loadGeneration) this.transferError = reason instanceof Error ? reason.message : "No se pudo consultar el historial de transferencias"; }
    } catch (reason) { if (requestId === this.loadGeneration) this.receiverError = reason instanceof Error ? reason.message : "La API receptora no está disponible"; }
    finally { if (requestId === this.loadGeneration) this.receiverLoading = false; this.changeDetector.markForCheck(); }
  }
  async loadMoreMovements(): Promise<void> {
    if (!this.nextMovementCursor || !this.accountId || this.receiverLoading) return;
    const requestId = this.loadGeneration; const accountId = this.accountId; const token = this.token.trim(); const cursor = this.nextMovementCursor;
    this.moreMovementsLoading = true; this.receiverError = null;
    try { const page = await createAccountClient("/api", token).getMovements(accountId, { limit: 25, cursor }); if (requestId === this.loadGeneration && accountId === this.accountId) { this.movements = [...this.movements, ...page.data]; this.nextMovementCursor = page.next_cursor; } }
    catch (reason) { if (requestId === this.loadGeneration) this.receiverError = reason instanceof Error ? reason.message : "No se pudieron cargar más movimientos"; }
    finally { if (requestId === this.loadGeneration) this.moreMovementsLoading = false; this.changeDetector.markForCheck(); }
  }
  downloadCsv(): void { const blob = new Blob([journalsToCsv(this.journals)], { type: "text/csv;charset=utf-8" }); const url = URL.createObjectURL(blob); const link = document.createElement("a"); link.href = url; link.download = `receiver-journals-${this.accountId}.csv`; link.click(); URL.revokeObjectURL(url); }
  async submitTransfer(): Promise<void> {
    const amount = Number(this.transferAmount); const amountMinor = Math.round(amount * 100);
    if (!this.token.trim() || !this.accountId || !this.transferDestinationAccountId.trim() || !Number.isFinite(amount) || amount <= 0 || !Number.isSafeInteger(amountMinor) || Math.abs(amount * 100 - amountMinor) > 1e-6) { this.transferError = "Ingresa una cuenta destino y un importe positivo con hasta dos decimales."; return; }
    const input: TransferInput = { sourceAccountId: this.accountId, destinationAccountId: this.transferDestinationAccountId.trim(), amountMinor, currency: this.balance?.currency ?? "USD" };
    const key = globalThis.crypto.randomUUID(); this.pendingTransfer = input; this.pendingTransferKey = key; await this.sendTransfer(input, key);
  }
  async retryPendingTransfer(): Promise<void> { if (this.pendingTransfer && this.pendingTransferKey) await this.sendTransfer(this.pendingTransfer, this.pendingTransferKey); }
  private async sendTransfer(input: TransferInput, key: string): Promise<void> {
    this.transferSending = true; this.transferError = null; this.transferNotice = null;
    try { const result = await createTransferApi("/api", this.token).create(input, key); this.transferNotice = `Transferencia local completada: ${result.transaction_id}`; this.pendingTransfer = null; this.pendingTransferKey = null; this.transferDestinationAccountId = ""; this.transferAmount = ""; await this.loadReceiver(); }
    catch (reason) { if (reason instanceof TransferApiError && reason.status < 500) { this.pendingTransfer = null; this.pendingTransferKey = null; } this.transferError = reason instanceof Error ? reason.message : "No se pudo confirmar la transferencia"; }
    finally { this.transferSending = false; this.changeDetector.markForCheck(); }
  }
  async loadMoreTransfers(): Promise<void> {
    if (!this.nextTransferCursor || !this.token.trim() || !this.accountId) return;
    this.transferSending = true; this.transferError = null;
    try { const page = await createTransferApi("/api", this.token).read(this.accountId, { limit: 25, cursor: this.nextTransferCursor }); this.transfers = [...this.transfers, ...page.data]; this.nextTransferCursor = page.next_cursor; }
    catch (reason) { this.transferError = reason instanceof Error ? reason.message : "No se pudieron cargar más transferencias"; }
    finally { this.transferSending = false; this.changeDetector.markForCheck(); }
  }
  stateLabel(state: TransferState): string { return STATE_LABELS[state]; }
  formatAmount(amountMinor: number, currency: string): string { return new Intl.NumberFormat("es-EC", { style: "currency", currency, minimumFractionDigits: 2 }).format(amountMinor / 100); }
}
