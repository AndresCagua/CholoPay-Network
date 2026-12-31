package com.cholopay.bankcore.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.UUID;

@Component
public class AdapterRequestAuthenticator {
    private final String secret;
    private static final long MAX_SKEW_SECONDS = 300;
    private final AdapterRequestReplayStore replayStore;
    private final AdapterHmacKeyRing keyRing;

    @Autowired
    public AdapterRequestAuthenticator(@Value("${NETWORK_ADAPTER_SECRET:}") String secret,
                                       @Value("${NETWORK_ADAPTER_HMAC_KEY_FILE:}") String keyFile,
                                       AdapterRequestReplayStore replayStore) {
        this.secret = secret;
        this.keyRing = keyFile == null || keyFile.isBlank() ? null : new AdapterHmacKeyRing(Path.of(keyFile));
        this.replayStore = replayStore;
    }

    public AdapterRequestAuthenticator(String secret, AdapterRequestReplayStore replayStore) {
        this(secret, "", replayStore);
    }

    public boolean verify(String timestamp, String requestId, String payload, String providedSignature) {
        if ((keyRing == null && (secret == null || secret.isBlank())) || timestamp == null || requestId == null || providedSignature == null) return false;
        long validFromEpochSecond;
        long validThroughEpochSecond;
        UUID nonce;
        try {
            long seconds = Long.parseLong(timestamp);
            validFromEpochSecond = Math.subtractExact(seconds, MAX_SKEW_SECONDS);
            validThroughEpochSecond = Math.addExact(seconds, MAX_SKEW_SECONDS);
            nonce = UUID.fromString(requestId);
        } catch (IllegalArgumentException | ArithmeticException e) { return false; }
        List<String> keys;
        try { keys = keyRing == null ? List.of(secret) : keyRing.verificationKeys(); }
        catch (IllegalStateException e) { return false; }
        boolean matched = false;
        for (String key : keys) {
            String expected = sign(timestamp, requestId, payload, key);
            matched |= MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), providedSignature.getBytes(StandardCharsets.US_ASCII));
        }
        if (!matched) return false;
        // Admission and cleanup both use PostgreSQL time.
        return replayStore.consume(nonce, validFromEpochSecond, validThroughEpochSecond);
    }

    public String sign(String timestamp, String requestId, String payload) {
        String signingSecret = keyRing == null ? secret : keyRing.active();
        return sign(timestamp, requestId, payload, signingSecret);
    }

    private static String sign(String timestamp, String requestId, String payload, String signingSecret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(signingSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal((timestamp + "." + requestId + "." + payload).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException("no se pudo firmar la solicitud del adaptador", e); }
    }
}
