package com.cholopay.bankcore.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class AdapterRequestReplayStore {
    private static final String DB_EPOCH_SECOND = "floor(extract(epoch FROM clock_timestamp()))::bigint";
    private final JdbcTemplate jdbc;

    public AdapterRequestReplayStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean consume(UUID requestId, long validFrom, long validThrough) {
        // Check again after the unique-index operation, which may have waited on another transaction.
        return jdbc.query("""
                INSERT INTO adapter_request_nonce (request_id, expires_at_epoch_second)
                SELECT ?, ? WHERE %1$s BETWEEN ? AND ?
                ON CONFLICT (request_id) DO NOTHING
                RETURNING %1$s BETWEEN ? AND ?
                """.formatted(DB_EPOCH_SECOND),
                rs -> rs.next() && rs.getBoolean(1), requestId, validThrough, validFrom, validThrough,
                validFrom, validThrough);
    }

    @Scheduled(fixedDelay = 1000)
    public void purgeExpired() {
        jdbc.update("""
                DELETE FROM adapter_request_nonce WHERE request_id IN (
                    SELECT request_id FROM adapter_request_nonce
                    WHERE expires_at_epoch_second < %s
                    ORDER BY expires_at_epoch_second
                    LIMIT 1000 FOR UPDATE SKIP LOCKED
                )
                """.formatted(DB_EPOCH_SECOND));
    }
}
