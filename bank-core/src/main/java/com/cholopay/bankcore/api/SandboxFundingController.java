package com.cholopay.bankcore.api;

import com.cholopay.bankcore.service.SandboxFundingService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.converter.HttpMessageNotReadableException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@RestController
@RequestMapping("/internal/v1/sandbox/funding")
public class SandboxFundingController {
    private final SandboxFundingService service;
    private final boolean enabled;
    private final String operatorToken;
    private final String participantId;

    public SandboxFundingController(SandboxFundingService service,
                                    @Value("${cholopay.sandbox-funding.enabled:false}") boolean enabled,
                                    @Value("${cholopay.sandbox-funding.operator-token:}") String operatorToken,
                                    @Value("${cholopay.participant-id:}") String participantId) {
        this.service = service;
        this.enabled = enabled;
        this.operatorToken = operatorToken;
        this.participantId = participantId;
    }

    @PostMapping
    public ResponseEntity<?> fund(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) FundingRequest request) {
        if (!enabled) return problem(404, "sandbox_funding_disabled", "el fondeo sandbox no está habilitado");
        if (operatorToken == null || operatorToken.isBlank() || participantId == null || participantId.isBlank())
            return problem(503, "configuration_missing", "la configuración del fondeo sandbox no está disponible");
        if (!authorized(authorization)) return problem(401, "unauthorized", "la autorización del operador no es válida");
        if (request == null || request.accountId() == null || request.amountMinor() <= 0
                || request.amountMinor() > SandboxFundingService.MAX_AMOUNT_MINOR)
            return problem(400, "invalid_request", "la cuenta y un amount_minor entre 1 y 100000 son obligatorios");
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 128)
            return problem(400, "invalid_idempotency_key", "Idempotency-Key debe tener entre 1 y 128 caracteres");

        try {
            var receipt = service.fund(request.accountId(), request.amountMinor(), idempotencyKey);
            return ResponseEntity.status(receipt.replayed() ? 200 : 201)
                    .contentType(MediaType.APPLICATION_JSON).body(receipt);
        } catch (SandboxFundingService.AccountNotAvailableException e) {
            return problem(404, "account_not_found", "la cuenta de destino no está disponible");
        } catch (SandboxFundingService.IdempotencyConflictException e) {
            return problem(409, "idempotency_conflict", e.getMessage());
        } catch (SandboxFundingService.InsufficientSandboxFundsException e) {
            return problem(422, "insufficient_sandbox_funds", e.getMessage());
        } catch (IllegalArgumentException e) {
            return problem(400, "invalid_request", e.getMessage());
        } catch (IllegalStateException e) {
            return problem(503, "sandbox_funding_unavailable", e.getMessage());
        } catch (DataAccessException e) {
            return problem(503, "storage_unavailable", "el fondeo sandbox no está disponible");
        }
    }

    private boolean authorized(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ") || authorization.length() <= 7) return false;
        byte[] expected = operatorToken.getBytes(StandardCharsets.UTF_8);
        byte[] supplied = authorization.substring(7).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, supplied);
    }

    private ResponseEntity<Problem> problem(int status, String code, String detail) {
        String title = switch (code) {
            case "unauthorized" -> "Autorización inválida";
            case "configuration_missing", "sandbox_funding_disabled", "sandbox_funding_unavailable", "storage_unavailable" -> "Fondeo no disponible";
            case "account_not_found" -> "Cuenta no disponible";
            case "idempotency_conflict" -> "Conflicto de idempotencia";
            case "insufficient_sandbox_funds" -> "Fondos sandbox insuficientes";
            default -> "Solicitud inválida";
        };
        return ResponseEntity.status(status).contentType(MediaType.valueOf("application/problem+json"))
                .body(new Problem("https://api.cholopay.dev/problems/" + code, title, status, detail, code));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Problem> malformedJson(HttpMessageNotReadableException ignored) {
        return problem(400, "malformed_request", "el JSON de la solicitud no es válido");
    }

    public record FundingRequest(@com.fasterxml.jackson.annotation.JsonProperty("account_id") UUID accountId,
                                 @com.fasterxml.jackson.annotation.JsonProperty("amount_minor") long amountMinor) {}
    public record Problem(String type, String title, int status, String detail, String code) {}
}