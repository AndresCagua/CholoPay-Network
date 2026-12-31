package com.cholopay.bankcore.service;

import com.cholopay.bankcore.service.CholoKeyDirectoryClient.DirectoryEntry;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class JdbcCholoKeyServicePreviewTest {
    private static final UUID LOCAL=UUID.fromString("00000000-0000-4000-8000-000000000011");
    private static final UUID REMOTE=UUID.fromString("00000000-0000-4000-8000-000000000022");

    @Test void remotePreviewResolvesOwnerBeforeAnySenderQrRowLookup() throws Exception {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        CholoKeyDirectoryClient directory=mock(CholoKeyDirectoryClient.class);
        UUID keyId=UUID.randomUUID();
        when(directory.get(keyId)).thenReturn(new DirectoryEntry(keyId,UUID.randomUUID(),REMOTE,"PHONE","+0000001234",UUID.randomUUID().toString(),"PERSONAL","ACTIVE",1));
        var service=service(jdbc,directory);

        CholoKeyService.Preview result=service.previewQr("bank-local",LOCAL,UUID.randomUUID(),payload(keyId));

        assertEquals(REMOTE,result.ownerParticipantId());
        assertEquals(keyId,result.qrKeyId());
        assertNotNull(result.payloadHash());
        verify(directory).get(keyId);
        verifyNoInteractions(jdbc);
    }

    @Test void ownerPreviewVerifiesItsQrAndLocalAccountCurrencyAndOmitsStaticAmount() throws Exception {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        CholoKeyDirectoryClient directory=mock(CholoKeyDirectoryClient.class);
        UUID keyId=UUID.randomUUID(), accountId=UUID.randomUUID();
        when(directory.get(keyId)).thenReturn(new DirectoryEntry(keyId,UUID.randomUUID(),LOCAL,"PHONE","+0000001234",accountId.toString(),"PERSONAL","ACTIVE",1));
        when(jdbc.queryForObject(anyString(),eq(Integer.class),any(),any())).thenReturn(1);
        when(jdbc.queryForObject(anyString(),eq(String.class),eq(accountId),eq("bank-local"))).thenReturn("USD");
        var service=service(jdbc,directory);

        CholoKeyService.Preview result=service.ownerPreview("bank-local",LOCAL,payload(keyId));

        assertEquals(LOCAL,result.ownerParticipantId());
        assertEquals("bank-local",result.ownerParticipantCode());
        assertEquals(keyId,result.qrKeyId());
        assertEquals("STATIC",result.kind());
        assertNull(result.amountMinor());
        assertEquals("USD",result.currency());
        verify(jdbc).queryForObject(contains("public_cholokey_qr_static"),eq(Integer.class),any(),eq(keyId));
        verify(jdbc).queryForObject(contains("ledger_account"),eq(String.class),eq(accountId),eq("bank-local"));
    }

    private static JdbcCholoKeyService service(JdbcTemplate jdbc,CholoKeyDirectoryClient directory) {
        return new JdbcCholoKeyService(jdbc,directory,new ObjectMapper(),mock(JdbcInternalTransferService.class),
                mock(JdbcQrReservationService.class),mock(JdbcQrInterbankWorkRepository.class),false,"");
    }
    private static String payload(UUID keyId) {
        String json="{\"version\":\"1\",\"kind\":\"STATIC\",\"synthetic\":true,\"key_id\":\""+keyId+"\",\"key_type\":\"PHONE\"}";
        return "cholokey.qr.v1."+Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
}
