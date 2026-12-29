package com.cholopay.bankcore;

import com.cholopay.bankcore.service.JdbcQrInterbankWorkRepository;
import com.cholopay.bankcore.service.QrInterbankRecoveryService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class QrInterbankOwnerClaimIdentityTest {
    @Test void staticOwnerClaimMayOmitDynamicOnlyFields() throws Exception {
        UUID transfer=UUID.randomUUID(), event=UUID.randomUUID(), sourceParticipant=UUID.randomUUID(), sourceAccount=UUID.randomUUID();
        UUID destinationParticipant=UUID.randomUUID(), destinationAccount=UUID.randomUUID(), key=UUID.randomUUID(), correlation=UUID.randomUUID(), lease=UUID.randomUUID();
        JdbcQrInterbankWorkRepository.LeasedWork work = new JdbcQrInterbankWorkRepository.LeasedWork(transfer,event,"idem",sourceParticipant,sourceAccount,destinationParticipant,destinationAccount,250,"USD","p22-qr-v1","b".repeat(64),correlation,"static","PENDING",1,null,null,"STATIC","a".repeat(64),key,null,null,null,lease);
        ObjectNode response=new ObjectMapper().createObjectNode();
        response.put("transferId",transfer.toString()); response.put("idempotencyKey","idem"); response.put("destinationParticipantId",destinationParticipant.toString());
        response.put("destinationAccountId",destinationAccount.toString()); response.put("keyId",key.toString()); response.put("amountMinor",250); response.put("currency","USD");
        response.put("kind","STATIC"); response.put("payloadHash","a".repeat(64));
        assertDoesNotThrow(() -> invoke(work,response));
        response.put("status","UNKNOWN");
        assertThrows(IllegalArgumentException.class, () -> invoke(work,response));
        response.remove("status");
        response.put("payloadHash","c".repeat(64));
        assertThrows(IllegalArgumentException.class, () -> invoke(work,response));
    }

    private void invoke(JdbcQrInterbankWorkRepository.LeasedWork work,ObjectNode response) throws Exception {
        QrInterbankRecoveryService service=new QrInterbankRecoveryService(null,null,null,null,null,new ObjectMapper(),"BANCO_COSTA");
        Method method=QrInterbankRecoveryService.class.getDeclaredMethod("validateOwnerClaim",JdbcQrInterbankWorkRepository.LeasedWork.class,com.fasterxml.jackson.databind.JsonNode.class);
        method.setAccessible(true);
        try { method.invoke(service,work,response); }
        catch (InvocationTargetException e) { if (e.getCause() instanceof RuntimeException runtime) throw runtime; throw e; }
    }
}
