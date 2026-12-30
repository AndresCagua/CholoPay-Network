package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.OidcCustomerIdentity;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class WalletSessionController {
    private final ObjectProvider<OidcCustomerIdentity> identities;
    private final String participant;

    public WalletSessionController(ObjectProvider<OidcCustomerIdentity> identities,
            @Value("${cholopay.participant-id:}") String participant) {
        this.identities = identities;
        this.participant = participant;
    }

    @GetMapping("/v1/wallet/session")
    public ResponseEntity<?> session(@RequestHeader(value = "Authorization", required = false) String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7) || authorization.length() <= 7) {
            return ResponseEntity.status(401).body(Map.of("error", "unauthorized"));
        }
        OidcCustomerIdentity identity = identities.getIfAvailable();
        if (identity == null || participant == null || participant.isBlank()) {
            return ResponseEntity.status(503).body(Map.of("error", "identity_unavailable"));
        }
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(Map.of("session_id", identity.sessionId(authorization.substring(7), participant)));
        } catch (SecurityException ex) {
            return ResponseEntity.status(401).body(Map.of("error", "unauthorized"));
        } catch (RuntimeException ex) {
            return ResponseEntity.status(503).body(Map.of("error", "identity_unavailable"));
        }
    }
}
