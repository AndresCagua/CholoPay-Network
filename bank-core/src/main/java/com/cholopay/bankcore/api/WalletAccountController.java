package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.OidcCustomerIdentity;
import com.cholopay.bankcore.service.WalletAccountService;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class WalletAccountController {
    private final ObjectProvider<OidcCustomerIdentity> identities;
    private final WalletAccountService accounts;
    private final String participant;

    public WalletAccountController(ObjectProvider<OidcCustomerIdentity> identities, WalletAccountService accounts,
            @Value("${cholopay.participant-id:}") String participant) {
        this.identities = identities;
        this.accounts = accounts;
        this.participant = participant;
    }

    @GetMapping("/v1/wallet/accounts")
    public ResponseEntity<?> accounts(@RequestHeader(value = "Authorization", required = false) String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7) || authorization.length() <= 7) {
            return ResponseEntity.status(401).body(Map.of("error", "unauthorized"));
        }
        OidcCustomerIdentity identity = identities.getIfAvailable();
        if (identity == null || participant == null || participant.isBlank()) {
            return ResponseEntity.status(503).body(Map.of("error", "identity_unavailable"));
        }
        try {
            UUID customerId = identity.resolve(authorization.substring(7), participant);
            return ResponseEntity.ok(Map.of("accounts", accounts.accounts(participant, customerId)));
        } catch (SecurityException ex) {
            return ResponseEntity.status(401).body(Map.of("error", "unauthorized"));
        }
    }
}
