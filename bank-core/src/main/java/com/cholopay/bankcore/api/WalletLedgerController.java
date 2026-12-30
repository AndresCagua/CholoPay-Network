package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.OidcCustomerIdentity;
import com.cholopay.bankcore.service.JdbcPublicLedgerService;
import com.cholopay.bankcore.service.PublicAccountService;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class WalletLedgerController {
    private final ObjectProvider<OidcCustomerIdentity> identities;
    private final PublicAccountService accounts;
    private final JdbcPublicLedgerService ledger;
    private final String participant;

    public WalletLedgerController(ObjectProvider<OidcCustomerIdentity> identities, PublicAccountService accounts,
            JdbcPublicLedgerService ledger, @Value("${cholopay.participant-id:}") String participant) {
        this.identities = identities;
        this.accounts = accounts;
        this.ledger = ledger;
        this.participant = participant;
    }

    @GetMapping("/v1/wallet/accounts/{accountId}/balance")
    public ResponseEntity<?> balance(@PathVariable UUID accountId, @RequestHeader(value = "Authorization", required = false) String authorization) {
        UUID customer;
        try { customer = customer(authorization); }
        catch (org.springframework.dao.DataAccessException ex) { return identityUnavailable(); }
        if (customer == null) return unavailableOrUnauthorized(authorization);
        try {
            var result = accounts.balance(participant, customer, accountId);
            return result == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(result);
        } catch (org.springframework.dao.DataAccessException ex) { return storageUnavailable(); }
          catch (SecurityException ex) { return unauthorized(); }
    }

    @GetMapping("/v1/wallet/accounts/{accountId}/movements")
    public ResponseEntity<?> movements(@PathVariable UUID accountId, @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String cursor, @RequestHeader(value = "Authorization", required = false) String authorization) {
        return readLedger(accountId, limit, cursor, authorization, "movements");
    }

    @GetMapping("/v1/wallet/accounts/{accountId}/journals")
    public ResponseEntity<?> journals(@PathVariable UUID accountId, @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String cursor, @RequestHeader(value = "Authorization", required = false) String authorization) {
        return readLedger(accountId, limit, cursor, authorization, "journals");
    }

    @GetMapping(value = "/v1/wallet/accounts/{accountId}/journals/export", produces = "text/csv")
    public ResponseEntity<?> exportJournals(@PathVariable UUID accountId, @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String cursor, @RequestHeader(value = "Authorization", required = false) String authorization) {
        ResponseEntity<?> response = readLedger(accountId, limit, cursor, authorization, "journals");
        if (!response.getStatusCode().is2xxSuccessful()) return response;
        @SuppressWarnings("unchecked")
        var page = (PublicAccountService.PublicLedgerPage<PublicAccountService.PublicJournal>) response.getBody();
        StringBuilder csv = new StringBuilder("journal_id,transaction_id,idempotency_key,correlation_id,account_id,amount_minor,direction,currency,created_at\n");
        if (page != null) for (var journal : page.data()) for (var entry : journal.entries()) {
            csv.append(csv(journal.id())).append(',').append(csv(journal.transactionId())).append(',')
                    .append(csv(journal.idempotencyKey())).append(',').append(csv(journal.correlationId())).append(',')
                    .append(csv(entry.accountId())).append(',').append(entry.amountMinor()).append(',')
                    .append(csv(entry.direction())).append(',').append(csv(entry.currency())).append(',').append(csv(journal.createdAt())).append('\n');
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/csv"))
                .header("Content-Disposition", "attachment; filename=receiver-journals-page.csv")
                .header("X-Has-More", String.valueOf(page != null && page.nextCursor() != null)).body(csv.toString());
    }

    @GetMapping("/v1/wallet/accounts/{accountId}/transfers")
    public ResponseEntity<?> transfers(@PathVariable UUID accountId, @RequestParam(defaultValue = "25") int limit,
            @RequestParam(required = false) String cursor, @RequestHeader(value = "Authorization", required = false) String authorization) {
        return readLedger(accountId, limit, cursor, authorization, "transfers");
    }

    private ResponseEntity<?> readLedger(UUID accountId, int limit, String cursor, String authorization, String kind) {
        if (limit < 1 || limit > 100) return problem(400, "invalid_limit", "el límite debe estar entre 1 y 100");
        UUID customer;
        try { customer = customer(authorization); }
        catch (org.springframework.dao.DataAccessException ex) { return identityUnavailable(); }
        if (customer == null) return unavailableOrUnauthorized(authorization);
        try {
            Object page = switch (kind) {
                case "movements" -> ledger.movements(participant, customer, accountId, limit, cursor);
                case "journals" -> ledger.journals(participant, customer, accountId, limit, cursor);
                default -> ledger.transfers(participant, customer, accountId, limit, cursor);
            };
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(page);
        } catch (JdbcPublicLedgerService.AccountNotAccessibleException ex) { return problem(404, "account_not_found", "la cuenta no está disponible"); }
          catch (JdbcPublicLedgerService.InvalidCursorException ex) { return problem(400, "invalid_cursor", "el cursor no es válido o no corresponde a esta cuenta y recurso"); }
          catch (SecurityException ex) { return unauthorized(); }
          catch (org.springframework.dao.DataAccessException ex) { return storageUnavailable(); }
    }

    private UUID customer(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7) || authorization.length() <= 7) return null;
        if (participant == null || participant.isBlank()) return null;
        OidcCustomerIdentity identity = identities.getIfAvailable();
        if (identity == null) return null;
        try { return identity.resolve(authorization.substring(7), participant); }
        catch (SecurityException ex) { return null; }
    }

    private ResponseEntity<?> unavailableOrUnauthorized(String authorization) {
        if (authorization != null && (participant == null || participant.isBlank() || identities.getIfAvailable() == null))
            return identityUnavailable();
        return unauthorized();
    }
    private ResponseEntity<?> identityUnavailable() { return problem(503, "identity_unavailable", "la identidad de cliente no está disponible"); }
    private ResponseEntity<?> unauthorized() { return problem(401, "unauthorized", "la autorización del cliente no es válida"); }
    private ResponseEntity<?> storageUnavailable() { return problem(503, "storage_unavailable", "la consulta del ledger no está disponible"); }
    private ResponseEntity<PublicAccountController.Problem> problem(int status, String code, String detail) {
        String title = switch (code) {
            case "invalid_limit" -> "Límite inválido";
            case "account_not_found" -> "Cuenta no disponible";
            case "invalid_cursor" -> "Cursor inválido";
            case "storage_unavailable", "identity_unavailable" -> "Configuración no disponible";
            default -> "Autorización inválida";
        };
        return ResponseEntity.status(status).contentType(MediaType.valueOf("application/problem+json"))
                .body(new PublicAccountController.Problem("https://api.cholopay.dev/problems/" + code, title, status, detail, code));
    }
    private static String csv(Object value) {
        String text = String.valueOf(value == null ? "" : value);
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }
}
