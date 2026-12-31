package com.cholopay.bankcore.security;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("integration")
@SpringBootTest
class AdapterRequestReplayStoreIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired AdapterRequestReplayStore store;

    @Test
    void independentInstancesSharingTheDatabaseAdmitOneConcurrentRequest() throws Exception {
        UUID nonce = UUID.randomUUID();
        long now = Instant.now().getEpochSecond();
        var secondInstance = new AdapterRequestReplayStore(jdbc);
        var start = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return store.consume(nonce, now - 300, now + 300);
            });
            var second = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return secondInstance.consume(nonce, now - 300, now + 300);
            });
            assertNotEquals(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        }
        assertFalse(new AdapterRequestReplayStore(jdbc).consume(nonce, now - 300, now + 300));
    }

    @Test
    void postgresRejectsNoncesOutsideTheSignedWindowWithoutConsumingThem() {
        UUID expired = UUID.randomUUID();
        UUID premature = UUID.randomUUID();
        long now = Instant.now().getEpochSecond();
        assertFalse(store.consume(expired, now - 900, now - 300));
        assertFalse(store.consume(premature, now + 300, now + 900));
        assertTrue(store.consume(expired, now - 300, now + 300));
        assertTrue(store.consume(premature, now - 300, now + 300));
    }

    @Test
    void purgeReclaimsExpiredNonceWithoutRemovingLiveNonce() {
        UUID expiredNonce = UUID.randomUUID();
        UUID liveNonce = UUID.randomUUID();
        long now = Instant.now().getEpochSecond();
        jdbc.update("INSERT INTO adapter_request_nonce (request_id, expires_at_epoch_second) VALUES (?, ?)",
                expiredNonce, now - 300);
        assertTrue(store.consume(liveNonce, now - 300, now + 300));

        store.purgeExpired();

        assertTrue(store.consume(expiredNonce, now - 300, now + 300));
        assertFalse(store.consume(liveNonce, now - 300, now + 300));
    }
}
