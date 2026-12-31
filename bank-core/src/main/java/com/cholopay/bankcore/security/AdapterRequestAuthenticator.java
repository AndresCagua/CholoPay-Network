package com.cholopay.bankcore.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.UUID;

@Component
public class AdapterRequestAuthenticator {
    private static final long MAX_SKEW_SECONDS = 300;
    private final String secret;
    private final AdapterRequestReplayStore replayStore;

    @Autowired
    public AdapterRequestAuthenticator(@Value("${NETWORK_ADAPTER_SECRET:}") String secret,
                                       AdapterRequestReplayStore replayStore) {
        this.secret = secret;
        this.replayStore = replayStore;
    }

    public boolean verify(String timestamp, String requestId, String payload, String providedSignature) {
        if (secret == null || secret.isBlank() || timestamp == null || requestId == null || providedSignature == null) return false;
        long validFromEpochSecond;
        long validThroughEpochSecond;
        UUID nonce;
        try {
            long signedEpochSecond = Long.parseLong(timestamp);
            validFromEpochSecond = Math.subtractExact(signedEpochSecond, MAX_SKEW_SECONDS);
            validThroughEpochSecond = Math.addExact(signedEpochSecond, MAX_SKEW_SECONDS);
            nonce = UUID.fromString(requestId);
        } catch (IllegalArgumentException | ArithmeticException e) { return false; }
        String expected = sign(timestamp, requestId, payload);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), providedSignature.getBytes(StandardCharsets.US_ASCII))) return false;
        // Admission and cleanup both use PostgreSQL time; bank replicas need not agree on wall time.
        return replayStore.consume(nonce, validFromEpochSecond, validThroughEpochSecond);
    }

    public String sign(String timestamp, String requestId, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal((timestamp + "." + requestId + "." + payload).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException("no se pudo firmar la solicitud del adaptador", e); }
    }
}
