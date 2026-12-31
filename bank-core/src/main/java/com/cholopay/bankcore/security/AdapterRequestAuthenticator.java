package com.cholopay.bankcore.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Component
public class AdapterRequestAuthenticator {
    private static final long DEFAULT_MAX_SKEW_SECONDS = 300;

    private final String secret;
    private final Clock clock;
    private final long maxSkewSeconds;
    private final AdapterRequestReplayStore replayStore;
    private final AdapterHmacKeyRing keyRing;

    @Autowired
    public AdapterRequestAuthenticator(@Value("${NETWORK_ADAPTER_SECRET:}") String secret,
                                       @Value("${NETWORK_ADAPTER_HMAC_KEY_FILE:}") String keyFile,
                                       AdapterRequestReplayStore replayStore) {
        this(secret, keyFile, Clock.systemUTC(), DEFAULT_MAX_SKEW_SECONDS, replayStore);
    }

    public AdapterRequestAuthenticator(String secret, AdapterRequestReplayStore replayStore) {
        this(secret, "", Clock.systemUTC(), DEFAULT_MAX_SKEW_SECONDS, replayStore);
    }

    public AdapterRequestAuthenticator(String secret, String keyFile, AdapterRequestReplayStore replayStore) {
        this(secret, keyFile, Clock.systemUTC(), DEFAULT_MAX_SKEW_SECONDS, replayStore);
    }

    AdapterRequestAuthenticator(String secret, Clock clock, long maxSkewSeconds,
                                AdapterRequestReplayStore replayStore) {
        this(secret, "", clock, maxSkewSeconds, replayStore);
    }

    private AdapterRequestAuthenticator(String secret, String keyFile, Clock clock, long maxSkewSeconds,
                                        AdapterRequestReplayStore replayStore) {
        if (maxSkewSeconds < 0) throw new IllegalArgumentException("maxSkewSeconds must not be negative");
        this.secret = secret;
        this.clock = Objects.requireNonNull(clock);
        this.maxSkewSeconds = maxSkewSeconds;
        this.replayStore = Objects.requireNonNull(replayStore);
        this.keyRing = keyFile == null || keyFile.isBlank() ? null : new AdapterHmacKeyRing(Path.of(keyFile));
    }

    public boolean verify(String timestamp, String requestId, String payload, String providedSignature) {
        if ((keyRing == null && (secret == null || secret.isBlank()))
                || timestamp == null || requestId == null || providedSignature == null) return false;

        long seconds;
        long validFromEpochSecond;
        long validThroughEpochSecond;
        UUID nonce;
        try {
            seconds = Long.parseLong(timestamp);
            validFromEpochSecond = Math.subtractExact(seconds, maxSkewSeconds);
            validThroughEpochSecond = Math.addExact(seconds, maxSkewSeconds);
            nonce = UUID.fromString(requestId);
        } catch (IllegalArgumentException | ArithmeticException e) {
            return false;
        }

        long now = Instant.now(clock).getEpochSecond();
        long earliestAccepted;
        long latestAccepted;
        try {
            earliestAccepted = Math.subtractExact(now, maxSkewSeconds);
            latestAccepted = Math.addExact(now, maxSkewSeconds);
        } catch (ArithmeticException e) {
            return false;
        }
        if (seconds < earliestAccepted || seconds > latestAccepted) return false;

        List<String> keys;
        try {
            keys = keyRing == null ? List.of(secret) : keyRing.verificationKeys();
        } catch (IllegalStateException e) {
            return false;
        }
        boolean matched = false;
        for (String key : keys) {
            String expected = sign(timestamp, requestId, payload, key);
            matched |= MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                    providedSignature.getBytes(StandardCharsets.US_ASCII));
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
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(
                    mac.doFinal((timestamp + "." + requestId + "." + payload).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("no se pudo firmar la solicitud del adaptador", e);
        }
    }
}
