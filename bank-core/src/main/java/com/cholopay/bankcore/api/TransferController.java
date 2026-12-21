package com.cholopay.bankcore.api;

import com.cholopay.bankcore.domain.Journal;
import com.cholopay.bankcore.service.JdbcInternalTransferService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/v1/transfers/internal")
public class TransferController {
    private final JdbcInternalTransferService service;
    private final String bankApiToken;

    public TransferController(JdbcInternalTransferService service, @Value("${BANK_API_TOKEN:}") String bankApiToken) {
        this.service = service;
        this.bankApiToken = bankApiToken;
    }

    @PostMapping
    public ResponseEntity<?> transfer(@RequestHeader(value = "Authorization", required = false) String authorization,
                                      @RequestHeader("Idempotency-Key") String key,
                                      @RequestBody TransferRequest request) {
        if (bankApiToken == null || bankApiToken.isBlank() || !authorizationEquals(authorization)) {
            return ResponseEntity.status(401).body(new ErrorResponse("unauthorized", "la autorización bancaria no es válida"));
        }
        Journal journal = service.transfer(request.sourceAccountId(), request.destinationAccountId(),
                request.amountMinor(), key, request.correlationId());
        return ResponseEntity.accepted().body(new TransferResponse(journal.transactionId(), "COMPLETED"));
    }

    private boolean authorizationEquals(String authorization) {
        return authorization != null && authorization.equals("Bearer " + bankApiToken);
    }

    public record TransferRequest(UUID sourceAccountId, UUID destinationAccountId, long amountMinor, UUID correlationId) {}
    public record TransferResponse(UUID transactionId, String state) {}
    public record ErrorResponse(String error, String message) {}

}
