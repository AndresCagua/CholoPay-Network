package com.cholopay.bankcore.security;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AdapterRequestAuthenticatorTest {
    private final long now = 1_700_000_000L;
    private final AdapterRequestReplayStore replayStore = mock(AdapterRequestReplayStore.class);
    private final AdapterRequestAuthenticator authenticator = new AdapterRequestAuthenticator("synthetic-secret", replayStore);

    @Test
    void acceptsCurrentSignedRequest() {
        String timestamp = Long.toString(now), requestId = UUID.randomUUID().toString(), payload = "delivery:event:transfer";
        when(replayStore.consume(UUID.fromString(requestId), now - 300, now + 300)).thenReturn(true);
        assertTrue(authenticator.verify(timestamp, requestId, payload, authenticator.sign(timestamp, requestId, payload)));
    }

    @Test
    void admissionUsesTheReplayStoreClockRatherThanTheApplicationClock() {
        UUID requestId = UUID.randomUUID();
        long databaseNow = now + 1_000;
        String timestamp = Long.toString(databaseNow);
        when(replayStore.consume(requestId, databaseNow - 300, databaseNow + 300)).thenReturn(true);
        assertTrue(authenticator.verify(timestamp, requestId.toString(), "payload",
                authenticator.sign(timestamp, requestId.toString(), "payload")));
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
    void rejectsExpiredAndTamperedRequests() {
        String requestId = UUID.randomUUID().toString();
        String signature = authenticator.sign(Long.toString(now), requestId, "payload");
        assertFalse(authenticator.verify(Long.toString(now - 301), requestId, "payload", signature));
        assertFalse(authenticator.verify(Long.toString(now), requestId, "tampered", signature));
        assertFalse(authenticator.verify("not-a-timestamp", requestId, "payload", signature));
        verifyNoInteractions(replayStore);
    }
}
