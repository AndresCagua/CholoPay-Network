package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.OidcCustomerIdentity;
import com.cholopay.bankcore.service.CholoKeyDirectoryClient;
import com.cholopay.bankcore.service.CholoKeyService;
import com.cholopay.bankcore.service.JdbcPublicAccountService;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Customer-only payment route; legacy bearers are never used as an OIDC fallback. */
@RestController
public class WalletQrPaymentController {
    private final ObjectProvider<OidcCustomerIdentity> identities;
    private final CholoKeyService payments;
    private final String participant;
    private final UUID participantUuid;
    private final UUID network;

    public WalletQrPaymentController(ObjectProvider<OidcCustomerIdentity> identities, CholoKeyService payments,
            @Value("${cholopay.participant-id:}") String participant,
            @Value("${PARTICIPANT_UUID:}") String participantUuid,
            @Value("${NETWORK_ID:}") String network) {
        this.identities = identities;
        this.payments = payments;
        this.participant = participant;
        this.participantUuid = uuid(participantUuid);
        this.network = uuid(network);
    }

    @PostMapping("/v1/wallet/qr/payments")
    public ResponseEntity<?> pay(@RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) CholoKeyController.PaymentRequest request) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7) || authorization.length() <= 7)
            return problem(401, "unauthorized");
        OidcCustomerIdentity identity = identities.getIfAvailable();
        if (identity == null || participant == null || participant.isBlank() || participantUuid == null || network == null)
            return problem(503, "configuration_missing");
        if (idempotencyKey == null || idempotencyKey.isBlank()) return problem(400, "missing_idempotency_key");
        if (request == null || request.sourceAccountId() == null || request.payload() == null || request.payload().isBlank()
                || (request.amountMinor() != null && request.amountMinor() <= 0)) return problem(400, "invalid_request");
        try {
            UUID customerId = identity.resolve(authorization.substring(7), participant);
            var result = payments.payQrForCustomer(participant, participantUuid, network, customerId,
                    request.sourceAccountId(), request.payload(), request.amountMinor(), idempotencyKey);
            var response = new CholoKeyController.QrPaymentResponse(result.transferId(), result.journalId(), result.eventId(),
                    result.state(), result.amountMinor(), result.currency(), result.reference());
            return "COMPLETED".equals(result.state()) ? ResponseEntity.ok(response) : ResponseEntity.accepted().body(response);
        } catch (SecurityException | JdbcPublicAccountService.AccountNotAccessibleException ex) {
            return problem(401, "unauthorized");
        } catch (CholoKeyService.PaymentException ex) {
            return problem(ex.status(), ex.code());
        } catch (CholoKeyDirectoryClient.DirectoryException ex) {
            return ex.status == 404 ? problem(409, "qr_unavailable") : problem(503, "directory_unavailable");
        } catch (DataAccessException ex) {
            return problem(503, "storage_unavailable");
        } catch (IllegalArgumentException ex) {
            return problem(400, "invalid_request");
        } catch (IllegalStateException ex) {
            return problem(503, "payment_unavailable");
        }
    }

    private static UUID uuid(String value) {
        try { return UUID.fromString(value); }
        catch (RuntimeException ex) { return null; }
    }

    private static ResponseEntity<CholoKeyController.Problem> problem(int status, String code) {
        return ResponseEntity.status(status).contentType(MediaType.valueOf("application/problem+json"))
                .body(new CholoKeyController.Problem("https://api.cholopay.dev/problems/" + code,
                        "Solicitud no válida", status, "El pago QR no está disponible", code));
    }
}
