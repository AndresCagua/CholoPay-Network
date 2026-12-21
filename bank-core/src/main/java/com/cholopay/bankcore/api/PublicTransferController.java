package com.cholopay.bankcore.api;

import com.cholopay.bankcore.domain.Journal;
import com.cholopay.bankcore.service.InternalTransferService;
import com.cholopay.bankcore.service.JdbcInternalTransferService;
import com.cholopay.bankcore.service.JdbcPublicAccountService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

@RestController
@RequestMapping("/v1/transfers")
public class PublicTransferController {
    private final JdbcInternalTransferService service;
    private final String participantId;
    private final String bankApiToken;

    public PublicTransferController(JdbcInternalTransferService service,
                                    @Value("${cholopay.participant-id:}") String participantId,
                                    @Value("${BANK_API_TOKEN:}") String bankApiToken) {
        this.service = service;
        this.participantId = participantId;
        this.bankApiToken = bankApiToken;
    }

    @PostMapping
    public ResponseEntity<?> transfer(@RequestHeader(value = "Authorization", required = false) String authorization,
                                      @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                      @RequestBody(required = false) TransferRequest request) {
        if (participantId == null || participantId.isBlank() || bankApiToken == null || bankApiToken.isBlank()) {
            return problem(503, "configuration_missing", "la configuración bancaria no está disponible");
        }
        String customerToken = customerToken(authorization);
        if (customerToken == null) return problem(401, "unauthorized", "la autorización del cliente no es válida");
        if (key == null || key.isBlank()) return problem(400, "missing_idempotency_key", "la clave de idempotencia es obligatoria");
        if (request == null) return problem(400, "invalid_transfer", "la solicitud de transferencia es obligatoria");
        try {
            UUID correlationId = request.correlationId() == null
                    ? UUID.nameUUIDFromBytes(("public-correlation:" + key).getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    : request.correlationId();
            Journal journal = service.transferForCustomer(participantId, customerToken, request.sourceAccountId(),
                    request.destinationAccountId(), request.amountMinor(), request.currency(), key, correlationId);
            return ResponseEntity.accepted().body(new TransferResponse(journal.transactionId(), journal.id(), "COMPLETED"));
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
        }
    }

    private String customerToken(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ") || authorization.length() <= 7) return null;
        String token = authorization.substring(7);
        return token.equals(bankApiToken) ? null : token;
    }

    private ResponseEntity<Problem> problem(int status, String code, String detail) {
        String title = switch (code) {
            case "unauthorized" -> "Autorización inválida";
            case "account_not_found" -> "Cuenta no disponible";
            case "idempotency_conflict" -> "Conflicto de idempotencia";
            case "insufficient_funds" -> "Fondos insuficientes";
            case "configuration_missing" -> "Configuración no disponible";
            default -> "Transferencia inválida";
        };
        return ResponseEntity.status(status).contentType(MediaType.valueOf("application/problem+json"))
                .body(new Problem("https://api.cholopay.dev/problems/" + code, title, status, detail, code));
    }

    public record TransferRequest(@JsonProperty("source_account_id") @JsonAlias("sourceAccountId") UUID sourceAccountId,
                                  @JsonProperty("destination_account_id") @JsonAlias("destinationAccountId") UUID destinationAccountId,
                                  @JsonProperty("amount_minor") @JsonAlias("amountMinor") long amountMinor,
                                  String currency,
                                  @JsonProperty("correlation_id") @JsonAlias("correlationId") UUID correlationId) {}
    public record TransferResponse(@com.fasterxml.jackson.annotation.JsonProperty("transaction_id") UUID transactionId,
                                   @com.fasterxml.jackson.annotation.JsonProperty("journal_id") UUID journalId, String state) {}
    public record Problem(String type, String title, int status, String detail, String code) {}

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    ResponseEntity<Problem> malformedJson(org.springframework.http.converter.HttpMessageNotReadableException ignored) {
        return problem(400, "invalid_transfer", "el JSON de la transferencia no es válido");
    }
}
