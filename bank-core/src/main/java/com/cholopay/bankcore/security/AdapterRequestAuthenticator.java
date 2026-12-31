package com.cholopay.bankcore.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

@Component
public class AdapterRequestAuthenticator {
    private final String secret;
    private final Clock clock;
    private final long maxSkewSeconds;
    private final AdapterRequestReplayStore replayStore;

    @Autowired
    public AdapterRequestAuthenticator(@Value("${NETWORK_ADAPTER_SECRET:}") String secret,
                                       AdapterRequestReplayStore replayStore) {
        this(secret, Clock.systemUTC(), 300, replayStore);
    }

    AdapterRequestAuthenticator(String secret, Clock clock, long maxSkewSeconds,
                                AdapterRequestReplayStore replayStore) {
        this.secret = secret;
        this.clock = clock;
        this.maxSkewSeconds = maxSkewSeconds;
        this.replayStore = replayStore;
    }

    public boolean verify(String timestamp, String requestId, String payload, String providedSignature) {
        if (secret == null || secret.isBlank() || timestamp == null || requestId == null || providedSignature == null) return false;
        long seconds;
        UUID nonce;
        try { seconds = Long.parseLong(timestamp); nonce = UUID.fromString(requestId); }
        catch (IllegalArgumentException e) { return false; }
        long now = Instant.now(clock).getEpochSecond();
        if (seconds < now - maxSkewSeconds || seconds > now + maxSkewSeconds) return false;
        String expected = sign(timestamp, requestId, payload);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), providedSignature.getBytes(StandardCharsets.US_ASCII))) return false;
        return replayStore.consume(nonce, seconds - maxSkewSeconds, seconds + maxSkewSeconds);
    }

    public String sign(String timestamp, String requestId, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal((timestamp + "." + requestId + "." + payload).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException("no se pudo firmar la solicitud del adaptador", e); }
    }
}
