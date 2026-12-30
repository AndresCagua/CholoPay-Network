package com.cholopay.bankcore.api;

import com.cholopay.bankcore.domain.Journal;
import com.cholopay.bankcore.domain.LedgerEntry;
import com.cholopay.bankcore.security.OidcCustomerIdentity;
import com.cholopay.bankcore.service.JdbcInternalTransferService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WalletTransferControllerTest {
    private final JdbcInternalTransferService service = mock(JdbcInternalTransferService.class);
    private final OidcCustomerIdentity identity = mock(OidcCustomerIdentity.class);
    @SuppressWarnings("unchecked") private final ObjectProvider<OidcCustomerIdentity> identities = mock(ObjectProvider.class);
    private final UUID customer = UUID.randomUUID(), source = UUID.randomUUID(), destination = UUID.randomUUID();
    private final MockMvc mvc;
    private final String body = "{\"sourceAccountId\":\"" + source + "\",\"destinationAccountId\":\"" + destination + "\",\"amountMinor\":25,\"currency\":\"USD\"}";

    WalletTransferControllerTest() {
        when(identities.getIfAvailable()).thenReturn(identity);
        mvc = MockMvcBuilders.standaloneSetup(new WalletTransferController(identities, service, "BANCO_SIERRA")).build();
    }

    @Test void requiresVerifiedOidcBearer() throws Exception {
        when(identity.resolve("valid", "BANCO_SIERRA")).thenReturn(customer);
        for (String authorization : new String[]{null, "Basic valid", "Bearer expired", "Bearer operator"}) {
            if (authorization != null && authorization.startsWith("Bearer ") && !authorization.equals("Bearer valid"))
                when(identity.resolve(authorization.substring(7), "BANCO_SIERRA")).thenThrow(new SecurityException());
            var request = post("/v1/wallet/transfers").header("Idempotency-Key", "wallet-1").contentType("application/json").content(body);
            if (authorization != null) request.header("Authorization", authorization);
            mvc.perform(request).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(service);
    }

    @Test void keepsLegacyTransferRequestAndResponseContract() throws Exception {
        UUID journal = UUID.randomUUID(), transaction = UUID.randomUUID();
        when(identity.resolve("valid", "BANCO_SIERRA")).thenReturn(customer);
        when(service.transferForCustomerId(eq("BANCO_SIERRA"), eq(customer), eq(source), eq(destination), eq(25L), eq("USD"), eq("legacy-key"), any(UUID.class)))
                .thenReturn(new Journal(journal, transaction, "key", UUID.randomUUID(), List.of(
                        new LedgerEntry(source, 25, LedgerEntry.Direction.DEBIT, "USD"),
                        new LedgerEntry(destination, 25, LedgerEntry.Direction.CREDIT, "USD")), Instant.now()));
        mvc.perform(post("/v1/wallet/transfers").header("Authorization", "Bearer valid").header("Idempotency-Key", "legacy-key")
                        .contentType("application/json").content(body))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.transaction_id").value(transaction.toString()))
                .andExpect(jsonPath("$.journal_id").value(journal.toString())).andExpect(jsonPath("$.state").value("COMPLETED"));
        verify(service).transferForCustomerId(eq("BANCO_SIERRA"), eq(customer), eq(source), eq(destination), eq(25L), eq("USD"), eq("legacy-key"), any(UUID.class));
    }

    @Test void identityBindingDatabaseFailureReturnsServiceUnavailable() throws Exception {
        when(identity.resolve("valid", "BANCO_SIERRA"))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("database unavailable"));
        mvc.perform(post("/v1/wallet/transfers").header("Authorization", "Bearer valid")
                        .header("Idempotency-Key", "wallet-1").contentType("application/json").content(body))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("storage_unavailable"));
        verifyNoInteractions(service);
    }

    @Test void missingIdempotencyKeyIsRejected() throws Exception {
        when(identity.resolve("valid", "BANCO_SIERRA")).thenReturn(customer);
        mvc.perform(post("/v1/wallet/transfers").header("Authorization", "Bearer valid").contentType("application/json").content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("missing_idempotency_key"));
        verifyNoInteractions(service);
    }
}
