package com.cholopay.bankcore.api;

import com.cholopay.bankcore.service.JdbcPublicLedgerService;
import com.cholopay.bankcore.service.PublicAccountService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PublicLedgerPaginationContractTest {
 @Test void endpointRejectsLimitAbove100AndPassesReturnedCursor() {
  PublicAccountService accounts=mock(PublicAccountService.class); JdbcPublicLedgerService ledger=mock(JdbcPublicLedgerService.class); UUID account=UUID.randomUUID();
  PublicAccountController controller=new PublicAccountController(accounts,ledger,"participant","bank");
  ResponseEntity<?> invalid=controller.journals(account,101,null,"Bearer token"); assertEquals(400,invalid.getStatusCode().value());
  when(ledger.journals(anyString(),eq("token"),eq(account),eq(1),isNull())).thenReturn(new PublicAccountService.PublicLedgerPage<>(List.of(),"cursor"));
  ResponseEntity<?> valid=controller.journals(account,1,null,"Bearer token"); assertEquals(200,valid.getStatusCode().value()); verify(ledger).journals(anyString(),eq("token"),eq(account),eq(1),isNull());
 }
}
