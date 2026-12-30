package com.cholopay.bankcore.api;

import com.cholopay.bankcore.domain.Journal;
import com.cholopay.bankcore.security.OidcCustomerIdentity;
import com.cholopay.bankcore.service.InternalTransferService;
import com.cholopay.bankcore.service.JdbcInternalTransferService;
import com.cholopay.bankcore.service.JdbcPublicAccountService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

@RestController
public class WalletTransferController {
    private final ObjectProvider<OidcCustomerIdentity> identities;
    private final JdbcInternalTransferService service;
    private final String participant;

    public WalletTransferController(ObjectProvider<OidcCustomerIdentity> identities, JdbcInternalTransferService service,
            @Value("${cholopay.participant-id:}") String participant) {
        this.identities = identities;
        this.service = service;
        this.participant = participant;
    }

    @PostMapping("/v1/wallet/transfers")
    public ResponseEntity<?> transfer(@RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) PublicTransferController.TransferRequest request) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7) || authorization.length() <= 7)
            return problem(401, "unauthorized", "la autorización del cliente no es válida");
        if (participant == null || participant.isBlank()) return problem(503, "configuration_missing", "la configuración bancaria no está disponible");
        OidcCustomerIdentity identity = identities.getIfAvailable();
        if (identity == null) return problem(503, "configuration_missing", "la configuración bancaria no está disponible");
        final UUID customerId;
        try { customerId = identity.resolve(authorization.substring(7), participant); }
        catch (SecurityException e) { return problem(401, "unauthorized", "la autorización del cliente no es válida"); }
        catch (org.springframework.dao.DataAccessException e) {
            return problem(503, "storage_unavailable", "la transferencia no está disponible");
        }
        if (key == null || key.isBlank()) return problem(400, "missing_idempotency_key", "la clave de idempotencia es obligatoria");
        if (request == null) return problem(400, "invalid_transfer", "la solicitud de transferencia es obligatoria");
        try {
            UUID correlationId = request.correlationId() == null
                    ? UUID.nameUUIDFromBytes(("public-correlation:" + key).getBytes(StandardCharsets.UTF_8))
                    : request.correlationId();
            Journal journal = service.transferForCustomerId(participant, customerId, request.sourceAccountId(),
                    request.destinationAccountId(), request.amountMinor(), request.currency(), key, correlationId);
            return ResponseEntity.accepted().body(new PublicTransferController.TransferResponse(journal.transactionId(), journal.id(), "COMPLETED"));
        } catch (SecurityException e) {
            return problem(401, "unauthorized", "la autorización del cliente no es válida");
        } catch (JdbcPublicAccountService.AccountNotAccessibleException e) {
            return problem(404, "account_not_found", "la cuenta no está disponible");
        } catch (InternalTransferService.IdempotencyConflictException e) {
            return problem(409, "idempotency_conflict", e.getMessage());
        } catch (IllegalStateException e) {
            return problem(422, "insufficient_funds", e.getMessage());
        } catch (IllegalArgumentException e) {
            return problem(400, "invalid_transfer", e.getMessage());
        } catch (org.springframework.dao.DataAccessException e) {
            return problem(503, "storage_unavailable", "la transferencia no está disponible");
        }
    }

    private ResponseEntity<PublicTransferController.Problem> problem(int status, String code, String detail) {
        String title = switch (code) {
            case "unauthorized" -> "Autorización inválida";
            case "account_not_found" -> "Cuenta no disponible";
            case "idempotency_conflict" -> "Conflicto de idempotencia";
            case "insufficient_funds" -> "Fondos insuficientes";
            case "configuration_missing", "storage_unavailable" -> "Configuración no disponible";
            default -> "Transferencia inválida";
        };
        return ResponseEntity.status(status).contentType(MediaType.valueOf("application/problem+json"))
                .body(new PublicTransferController.Problem("https://api.cholopay.dev/problems/" + code, title, status, detail, code));
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    ResponseEntity<PublicTransferController.Problem> malformedJson(org.springframework.http.converter.HttpMessageNotReadableException ignored) {
        return problem(400, "invalid_transfer", "el JSON de la transferencia no es válido");
    }
}
