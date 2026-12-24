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

class PublicLedgerExportContractTest {
 @Test void exportReportsContinuationForPageAndFalseAtEnd() {
  PublicAccountService accounts=mock(PublicAccountService.class); JdbcPublicLedgerService ledger=mock(JdbcPublicLedgerService.class); UUID account=UUID.randomUUID();
  when(ledger.journals(anyString(),eq("token"),eq(account),eq(1),isNull())).thenReturn(new PublicAccountService.PublicLedgerPage<>(List.of(),"next"));
  when(ledger.journals(anyString(),eq("token"),eq(account),eq(1),eq("next"))).thenReturn(new PublicAccountService.PublicLedgerPage<>(List.of(),null));
  PublicAccountController controller=new PublicAccountController(accounts,ledger,"participant","bank");
  ResponseEntity<?> first=controller.exportJournals(account,1,null,"Bearer token"); ResponseEntity<?> last=controller.exportJournals(account,1,"next","Bearer token");
  assertEquals("true",first.getHeaders().getFirst("X-Has-More")); assertEquals("false",last.getHeaders().getFirst("X-Has-More"));
 }
}
