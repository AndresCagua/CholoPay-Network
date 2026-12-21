package com.cholopay.bankcore;

import com.cholopay.bankcore.api.TransferController;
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

class TransferControllerTest {
    private final JdbcInternalTransferService service = mock(JdbcInternalTransferService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new TransferController(service, "bank-token")).build();
    private final UUID source = UUID.randomUUID();
    private final UUID destination = UUID.randomUUID();
    private final UUID correlation = UUID.randomUUID();
    private final String body = "{\"sourceAccountId\":\"" + source + "\",\"destinationAccountId\":\"" + destination + "\",\"amountMinor\":25,\"correlationId\":\"" + correlation + "\"}";

    @Test
    void rejectsMissingMalformedAndCustomerAuthorizationWithLegacyUnauthorizedContract() throws Exception {
        for (String authorization : new String[]{null, "Basic bank-token", "Bearer customer-token"}) {
            var request = post("/v1/transfers/internal").header("Idempotency-Key", "transfer-1")
                    .contentType("application/json").content(body);
            if (authorization != null) request.header("Authorization", authorization);
            mvc.perform(request).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error").value("unauthorized"))
                    .andExpect(jsonPath("$.message").value("la autorización bancaria no es válida"));
        }
        verifyNoInteractions(service);
    }

    @Test
    void preservesValidAdministrativeTransferPathAndIdempotencyArguments() throws Exception {
        UUID transaction = UUID.randomUUID();
        when(service.transfer(eq(source), eq(destination), eq(25L), eq("transfer-2"), eq(correlation)))
                .thenReturn(new Journal(UUID.randomUUID(), transaction, "transfer-2", correlation,
                        List.of(new LedgerEntry(source, 25, LedgerEntry.Direction.DEBIT, "USD"),
                                new LedgerEntry(destination, 25, LedgerEntry.Direction.CREDIT, "USD")), Instant.now()));

        mvc.perform(post("/v1/transfers/internal").header("Authorization", "Bearer bank-token")
                        .header("Idempotency-Key", "transfer-2").contentType("application/json").content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.transactionId").value(transaction.toString()))
                .andExpect(jsonPath("$.state").value("COMPLETED"));
        verify(service).transfer(source, destination, 25L, "transfer-2", correlation);
    }
}
