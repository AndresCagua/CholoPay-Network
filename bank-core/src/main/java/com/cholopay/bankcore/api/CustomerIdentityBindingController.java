package com.cholopay.bankcore.api;

import com.cholopay.bankcore.service.CustomerIdentityBindingService;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CustomerIdentityBindingController {
    private final CustomerIdentityBindingService service;
    private final String participant;
    private final String adminToken;

    public CustomerIdentityBindingController(CustomerIdentityBindingService service,
            @Value("${cholopay.participant-id:}") String participant,
            @Value("${BANK_API_TOKEN:}") String adminToken) {
        this.service = service;
        this.participant = participant;
        this.adminToken = adminToken;
    }

    @PostMapping("/internal/v1/customer-identity-bindings")
    public ResponseEntity<?> bind(@RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody(required = false) BindingRequest request) {
        if (participant == null || participant.isBlank() || adminToken == null || adminToken.isBlank()) {
            return ResponseEntity.status(503).body(Map.of("error", "configuration_missing"));
        }
        if (authorization == null || !MessageDigest.isEqual(authorization.getBytes(StandardCharsets.UTF_8),
                ("Bearer " + adminToken).getBytes(StandardCharsets.UTF_8))) {
            return ResponseEntity.status(401).body(Map.of("error", "unauthorized"));
        }
        if (request == null) return ResponseEntity.badRequest().body(Map.of("error", "invalid_request"));
        try {
            service.bind(participant, request.issuer(), request.subject(), request.customerId());
            return ResponseEntity.status(201).build();
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.unprocessableEntity().body(Map.of("error", "invalid_binding"));
        } catch (DuplicateKeyException ex) {
            return ResponseEntity.status(409).body(Map.of("error", "binding_exists"));
        }
    }

    public record BindingRequest(String issuer, String subject, @JsonProperty("customer_id") UUID customerId) {}
}
