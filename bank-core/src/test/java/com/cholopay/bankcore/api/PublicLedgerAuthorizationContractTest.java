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

class PublicLedgerAuthorizationContractTest {
 @Test void customerAuthorizationChecksOwnAccountAndRejectsForeignAccount() {
  PublicAccountService accounts = mock(PublicAccountService.class);
  JdbcPublicLedgerService ledger = mock(JdbcPublicLedgerService.class);
  UUID own = UUID.randomUUID(), foreign = UUID.randomUUID();
  when(ledger.movements(anyString(), eq("customer-token"), eq(own), eq(25), isNull())).thenReturn(new PublicAccountService.PublicLedgerPage<>(List.of(), null));
  when(ledger.movements(anyString(), eq("customer-token"), eq(foreign), eq(25), isNull())).thenThrow(new JdbcPublicLedgerService.AccountNotAccessibleException());
  PublicAccountController controller = new PublicAccountController(accounts, ledger, "participant-a", "bank-token");
  ResponseEntity<?> ownResponse = controller.movements(own, 25, null, "Bearer customer-token");
  ResponseEntity<?> foreignResponse = controller.movements(foreign, 25, null, "Bearer customer-token");
  assertEquals(200, ownResponse.getStatusCode().value());
  assertEquals(404, foreignResponse.getStatusCode().value());
  verify(ledger).movements(anyString(), eq("customer-token"), eq(own), eq(25), isNull());
 }
}
