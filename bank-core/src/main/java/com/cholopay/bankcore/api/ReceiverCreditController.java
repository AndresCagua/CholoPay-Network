package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.AdapterHmacKeyRing;
import com.cholopay.bankcore.security.AdapterRequestAuthenticator;
import com.cholopay.bankcore.service.ReceiverCreditService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/internal/v1/receiver-credits")
public class ReceiverCreditController {
    private final ReceiverCreditService service;
    private final AdapterRequestAuthenticator authenticator;
    private final String trustedProxyAddress;
    public ReceiverCreditController(ReceiverCreditService service, AdapterRequestAuthenticator authenticator,
                                    @Value("${receiver-credit.proxy-source-address:}") String trustedProxyAddress) {
        this.service = service;
        this.authenticator = authenticator;
        this.trustedProxyAddress = trustedProxyAddress;
    }

    @PostMapping
    public ResponseEntity<ReceiverCreditService.Receipt> apply(
            @RequestHeader("X-CholoPay-Request-Timestamp") String timestamp,
            @RequestHeader("X-CholoPay-Request-Id") String requestId,
            @RequestHeader("X-CholoPay-Signature") String signature,
            @RequestHeader(value = "X-Transport-Peer", required = false) String transportPeer,
            HttpServletRequest httpRequest,
            @RequestBody ReceiverCreditRequest request) {
        if (!trustedProxyAddress.isBlank()
                && (!trustedProxyAddress.equals(httpRequest.getRemoteAddr()) || !"cholonet".equals(transportPeer))) {
            return ResponseEntity.status(403).build();
        }
        try {
            if (!authenticator.verify(timestamp, requestId, canonical(request), signature)) return ResponseEntity.status(401).build();
        } catch (AdapterHmacKeyRing.KeyFileReadException e) {
            return ResponseEntity.status(503).header("Retry-After", "1").build();
        }
        var receipt = service.apply(request.deliveryId(), request.eventId(), request.transferId(), request.destinationAccountId(), request.clearingAccountId(), request.amountMinor());
        return ResponseEntity.ok(receipt);
    }

    public record ReceiverCreditRequest(UUID deliveryId, UUID eventId, UUID transferId, UUID destinationAccountId, UUID clearingAccountId, long amountMinor) {}
    public static String canonical(ReceiverCreditRequest request) { return String.join(":", request.deliveryId().toString(), request.eventId().toString(), request.transferId().toString(), request.destinationAccountId().toString(), request.clearingAccountId().toString(), Long.toString(request.amountMinor()), "USD"); }
}
