package com.cholopay.bankcore.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AdapterRequestAuthenticatorTest {
    @TempDir Path directory;
    private final long now = 1_700_000_000L;
    private final AdapterRequestReplayStore replayStore = mock(AdapterRequestReplayStore.class);
    private final AdapterRequestAuthenticator authenticator = new AdapterRequestAuthenticator(
            "synthetic-secret", Clock.fixed(Instant.ofEpochSecond(now), ZoneOffset.UTC), 300, replayStore);

    @Test
    void acceptsCurrentSignedRequest() {
        String timestamp = Long.toString(now), requestId = UUID.randomUUID().toString(), payload = "delivery:event:transfer";
        when(replayStore.consume(UUID.fromString(requestId), now - 300, now + 300)).thenReturn(true);
        assertTrue(authenticator.verify(timestamp, requestId, payload, authenticator.sign(timestamp, requestId, payload)));
    }

    @Test
    void retainsFutureDatedNonceThroughItsLastValidSecond() {
        UUID requestId = UUID.randomUUID();
        String timestamp = Long.toString(now + 300);
        when(replayStore.consume(requestId, now, now + 600)).thenReturn(true);
        assertTrue(authenticator.verify(timestamp, requestId.toString(), "payload",
                authenticator.sign(timestamp, requestId.toString(), "payload")));
    }

    @Test
    void unavailableReplayStoreDoesNotAuthenticate() {
        UUID requestId = UUID.randomUUID();
        String timestamp = Long.toString(now);
        when(replayStore.consume(requestId, now - 300, now + 300))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("test outage"));
        assertThrows(org.springframework.dao.DataAccessResourceFailureException.class,
                () -> authenticator.verify(timestamp, requestId.toString(), "payload",
                        authenticator.sign(timestamp, requestId.toString(), "payload")));
    }

    @Test
    void reloadsActiveAndAcceptsPreviousOnlyDuringOverlap() throws Exception {
        Path file = directory.resolve("adapter-keys.json");
        Files.writeString(file, "{\"active\":\"synthetic-old-key\"}");
        AdapterRequestAuthenticator rotating = new AdapterRequestAuthenticator(
                "static-fallback", file.toString(), Clock.fixed(Instant.ofEpochSecond(now), ZoneOffset.UTC), 300, replayStore);
        String timestamp = Long.toString(now);
        String retiredId = UUID.randomUUID().toString();
        String retiredSignature = rotating.sign(timestamp, retiredId, "payload");

        Files.writeString(file, "{\"active\":\"synthetic-new-key\",\"previous\":\"synthetic-old-key\"}");
        String activeId = UUID.randomUUID().toString();
        String activeSignature = rotating.sign(timestamp, activeId, "payload");
        when(replayStore.consume(UUID.fromString(retiredId), now - 300, now + 300)).thenReturn(true);
        when(replayStore.consume(UUID.fromString(activeId), now - 300, now + 300)).thenReturn(true);
        assertTrue(rotating.verify(timestamp, retiredId, "payload", retiredSignature));
        assertTrue(rotating.verify(timestamp, activeId, "payload", activeSignature));

        Files.writeString(file, "{\"active\":\"synthetic-new-key\"}");
        assertFalse(rotating.verify(timestamp, retiredId, "payload", retiredSignature));
        assertFalse(rotating.verify(timestamp, activeId, "payload", activeSignature + "bad"));
    }

    @Test
    void rejectsConfiguredMissingFileInsteadOfFallingBackToStaticSecret() {
        AdapterRequestAuthenticator rotating = new AdapterRequestAuthenticator(
                "synthetic-secret", directory.resolve("missing.json").toString(),
                Clock.fixed(Instant.ofEpochSecond(now), ZoneOffset.UTC), 300, replayStore);
        String id = UUID.randomUUID().toString(), timestamp = Long.toString(now);
        String staticSignature = authenticator.sign(timestamp, id, "payload");
        assertThrows(AdapterHmacKeyRing.KeyFileReadException.class,
                () -> rotating.verify(timestamp, id, "payload", staticSignature));
        assertThrows(AdapterHmacKeyRing.KeyFileReadException.class, () -> rotating.sign(timestamp, id, "payload"));
        verifyNoInteractions(replayStore);
    }

    @Test
    void rejectsExpiredAndTamperedRequests() {
        String requestId = UUID.randomUUID().toString();
        String signature = authenticator.sign(Long.toString(now), requestId, "payload");
        assertFalse(authenticator.verify(Long.toString(now - 301), requestId, "payload", signature));
        assertFalse(authenticator.verify(Long.toString(now), requestId, "tampered", signature));
        assertFalse(authenticator.verify("not-a-timestamp", requestId, "payload", signature));
        verifyNoInteractions(replayStore);
    }
}
