package com.cholopay.bankcore;

import com.cholopay.bankcore.api.PublicTransferController;
import com.cholopay.bankcore.domain.Journal;
import com.cholopay.bankcore.domain.LedgerEntry;
import com.cholopay.bankcore.service.JdbcInternalTransferService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PublicTransferControllerTest {
    private final JdbcInternalTransferService service = mock(JdbcInternalTransferService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new PublicTransferController(service, "BANCO_SIERRA", "bank-token")).build();
    private final UUID source = UUID.randomUUID();
    private final UUID destination = UUID.randomUUID();
    private final UUID correlation = UUID.randomUUID();
    private final String body = "{\"sourceAccountId\":\"" + source + "\",\"destinationAccountId\":\"" + destination + "\",\"amountMinor\":25,\"currency\":\"USD\",\"correlationId\":\"" + correlation + "\"}";

    @Test
    void requiresCustomerBearerAndRejectsAdminToken() throws Exception {
        for (String authorization : new String[]{null, "Basic customer-token", "Bearer bank-token"}) {
            var request = post("/v1/transfers").header("Idempotency-Key", "public-1").contentType("application/json").content(body);
            if (authorization != null) request.header("Authorization", authorization);
            mvc.perform(request).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("unauthorized"));
        }
        verifyNoInteractions(service);
    }

    @Test
    void forwardsCustomerTransferAndReturnsJournalIdentifiers() throws Exception {
        UUID transaction = UUID.randomUUID();
        UUID journal = UUID.randomUUID();
        when(service.transferForCustomer(eq("BANCO_SIERRA"), eq("customer-token"), eq(source), eq(destination), eq(25L), eq("USD"), eq("public-2"), eq(correlation)))
                .thenReturn(new Journal(journal, transaction, "public-2", correlation,
                        List.of(new LedgerEntry(source, 25, LedgerEntry.Direction.DEBIT, "USD"), new LedgerEntry(destination, 25, LedgerEntry.Direction.CREDIT, "USD")), Instant.now()));

        mvc.perform(post("/v1/transfers").header("Authorization", "Bearer customer-token").header("Idempotency-Key", "public-2")
                        .contentType("application/json").content(body))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.transaction_id").value(transaction.toString()))
                .andExpect(jsonPath("$.journal_id").value(journal.toString())).andExpect(jsonPath("$.state").value("COMPLETED"));
    }

    @Test
    void malformedJsonReturnsProblemDetails() throws Exception {
        mvc.perform(post("/v1/transfers").header("Authorization", "Bearer customer-token")
                        .header("Idempotency-Key", "public-malformed").contentType("application/json").content("{not-json"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_transfer"))
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void omittedCorrelationIdIsGenerated() throws Exception {
        UUID transaction = UUID.randomUUID(), journal = UUID.randomUUID();
        when(service.transferForCustomer(eq("BANCO_SIERRA"), eq("customer-token"), eq(source), eq(destination), eq(25L), eq("USD"), eq("public-generated"), any(UUID.class)))
                .thenReturn(new Journal(journal, transaction, "public-generated", UUID.randomUUID(),
                        List.of(new LedgerEntry(source, 25, LedgerEntry.Direction.DEBIT, "USD"),
                                new LedgerEntry(destination, 25, LedgerEntry.Direction.CREDIT, "USD")), Instant.now()));
        String noCorrelation = "{\"sourceAccountId\":\"" + source + "\",\"destinationAccountId\":\"" + destination + "\",\"amountMinor\":25,\"currency\":\"USD\"}";
        mvc.perform(post("/v1/transfers").header("Authorization", "Bearer customer-token").header("Idempotency-Key", "public-generated")
                        .contentType("application/json").content(noCorrelation)).andExpect(status().isAccepted());
    }

    @Test
    void mapsValidationAndConflictToProblemDetails() throws Exception {
        when(service.transferForCustomer(any(), any(), any(), any(), anyLong(), any(), any(), any()))
                .thenThrow(new IllegalArgumentException("la moneda debe ser USD"));
        mvc.perform(post("/v1/transfers").header("Authorization", "Bearer customer-token").header("Idempotency-Key", "public-3")
                        .contentType("application/json").content(body)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_transfer"));
    }
}
