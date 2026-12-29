package com.cholopay.bankcore.service;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class WalletAccountService {
    private final JdbcTemplate jdbc;

    public WalletAccountService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public List<PublicAccountService.PublicAccount> accounts(String participant, UUID customerId) {
        if (participant == null || participant.isBlank() || customerId == null) throw new SecurityException();
        return jdbc.query("SELECT a.id, a.currency, a.posted_balance_minor, a.posted_balance_minor - a.reserved_balance_minor "
                        + "FROM ledger_account a JOIN public_customer c ON c.id = a.customer_id "
                        + "WHERE c.participant_id = ? AND c.id = ? AND a.participant_id = ? ORDER BY a.id",
                (rs, row) -> new PublicAccountService.PublicAccount(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getLong(3), rs.getLong(4)), participant, customerId, participant);
    }
}
