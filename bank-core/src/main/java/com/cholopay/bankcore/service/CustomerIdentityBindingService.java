package com.cholopay.bankcore.service;

import java.net.URI;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CustomerIdentityBindingService {
    private final JdbcTemplate jdbc;

    public CustomerIdentityBindingService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional
    public void bind(String participant, String issuer, String subject, UUID customerId) {
        if (participant == null || participant.isBlank() || customerId == null || issuer == null || issuer.length() > 512
                || subject == null || subject.isBlank() || subject.length() > 255 || !subject.equals(subject.trim())) {
            throw new IllegalArgumentException("invalid identity binding");
        }
        URI uri;
        try { uri = URI.create(issuer); }
        catch (IllegalArgumentException ex) { throw new IllegalArgumentException("invalid identity issuer"); }
        if (!uri.isAbsolute() || uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                || uri.getQuery() != null || !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))) {
            throw new IllegalArgumentException("invalid identity issuer");
        }
        int inserted = jdbc.update("INSERT INTO customer_identity_binding (id, participant_id, issuer, subject, customer_id) "
                        + "SELECT ?, participant_id, ?, ?, id FROM public_customer WHERE id = ? AND participant_id = ?",
                UUID.randomUUID(), issuer, subject, customerId, participant);
        if (inserted != 1) throw new IllegalArgumentException("customer not available");
    }
}
