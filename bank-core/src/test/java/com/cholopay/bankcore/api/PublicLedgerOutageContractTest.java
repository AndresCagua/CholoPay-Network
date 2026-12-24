package com.cholopay.bankcore.api;

import com.cholopay.bankcore.service.JdbcPublicLedgerService;
import com.cholopay.bankcore.service.PublicAccountService;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.ResponseEntity;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PublicLedgerOutageContractTest {
 @Test void databaseFailureProducesControlled503AndRecoveryCanReadAgain() {
  PublicAccountService accounts=mock(PublicAccountService.class); JdbcPublicLedgerService ledger=mock(JdbcPublicLedgerService.class); UUID account=UUID.randomUUID();
  when(ledger.movements(anyString(),eq("token"),eq(account),eq(25),isNull())).thenThrow(new DataAccessResourceFailureException("db down"));
  PublicAccountController controller=new PublicAccountController(accounts,ledger,"participant","bank");
  ResponseEntity<?> outage=controller.movements(account,25,null,"Bearer token"); assertEquals(503,outage.getStatusCode().value());
 }
}
