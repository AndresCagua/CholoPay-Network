package com.cholopay.bankcore;

import com.cholopay.bankcore.service.CholoKeyDirectoryClient;
import com.cholopay.bankcore.service.CholoKeyService;
import com.cholopay.bankcore.service.JdbcCholoKeyService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

@Tag("integration")
@SpringBootTest
@TestPropertySource(properties = {"cholopay.participant-id=BANCO_SIERRA", "QR_OWNER_CLAIM_TOKEN=owner-secret"})
class QrOwnerClaimLifecycleIntegrationTest {
    @Autowired JdbcCholoKeyService service;
    @Autowired JdbcTemplate jdbc;
    @MockBean CholoKeyDirectoryClient directory;
    private final UUID participant=UUID.fromString("00000000-0000-4000-8000-000000000102");
    private final UUID key=UUID.randomUUID();
    private final UUID account=UUID.randomUUID();
    private final String staticHash="a".repeat(64);
    private final String dynamicHash="b".repeat(64);

    @AfterEach void cleanup() {
        jdbc.update("DELETE FROM qr_owner_claim WHERE payload_hash IN (?,?)",staticHash,dynamicHash);
        jdbc.update("DELETE FROM public_cholokey_qr_dynamic q WHERE payload_hash=? AND NOT EXISTS (SELECT 1 FROM qr_owner_claim_rejection r WHERE r.payload_id=q.payload_id)",dynamicHash);
        jdbc.update("DELETE FROM public_cholokey_qr_static WHERE payload_hash=?",staticHash);
    }

    @Test void ownerClaimsRejectMissingOrWrongServiceCredentials() {
        assertThrows(SecurityException.class, () -> service.claimOwnerQr(null,UUID.randomUUID(),participant,account,key,125,"USD","STATIC",staticHash,null,null,null,"auth-test"));
        assertThrows(SecurityException.class, () -> service.claimOwnerQr("wrong",UUID.randomUUID(),participant,account,key,125,"USD","STATIC",staticHash,null,null,null,"auth-test"));
    }

    @Test void ownerClaimsBindTransferAndIdempotencyWhileStaticRemainsReusable() {
        when(directory.get(key)).thenReturn(new CholoKeyDirectoryClient.DirectoryEntry(key,UUID.randomUUID(),participant,"RANDOM","static",account.toString(),"PERSONAL","ACTIVE",1));
        jdbc.update("INSERT INTO public_cholokey_qr_static(payload_hash,key_id) VALUES (?,?)",staticHash,key);
        UUID first=UUID.randomUUID();
        CholoKeyService.OwnerClaim created=service.claimOwnerQr("owner-secret",first,participant,account,key,125,"USD","STATIC",staticHash,null,null,null,"static-1");
        CholoKeyService.OwnerClaim replay=service.claimOwnerQr("owner-secret",first,participant,account,key,125,"USD","STATIC",staticHash,null,null,null,"static-1");
        assertEquals(true,replay.replayed());
        assertThrows(JdbcCholoKeyService.OwnerClaimConflictException.class,()->service.claimOwnerQr("owner-secret",first,participant,account,key,126,"USD","STATIC",staticHash,null,null,null,"static-1"));
        service.claimOwnerQr("owner-secret",UUID.randomUUID(),participant,account,key,125,"USD","STATIC",staticHash,null,null,null,"static-2");
        assertEquals(first,created.transferId());
    }

    @Test @Transactional void expiredDynamicOwnerClaimPersistsReplayableTerminalRejection() {
        UUID dynamicKey=UUID.randomUUID(), payload=UUID.randomUUID(), transfer=UUID.randomUUID();
        Instant expiry=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS).minusSeconds(1);
        when(directory.get(dynamicKey)).thenReturn(new CholoKeyDirectoryClient.DirectoryEntry(dynamicKey,UUID.randomUUID(),participant,"RANDOM","dynamic",account.toString(),"PERSONAL","ACTIVE",1));
        jdbc.update("INSERT INTO public_cholokey_qr_dynamic(payload_id,key_id,payload_hash,amount_minor,reference,expires_at) VALUES (?,?,?,?,?,?)",payload,dynamicKey,dynamicHash,125,"expired-ref",java.sql.Timestamp.from(expiry));

        CholoKeyService.OwnerClaim rejection=assertDoesNotThrow(() -> service.claimOwnerQr("owner-secret",transfer,participant,account,dynamicKey,125,"USD","DYNAMIC",dynamicHash,payload,expiry,"expired-ref","expired-"+transfer));
        assertEquals("REJECTED_TERMINAL_EVIDENCE",rejection.status());
        UUID decision=rejection.decisionId();
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM qr_owner_claim_rejection WHERE transfer_id=? AND decision_id=?",Integer.class,transfer,decision));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qr_owner_claim WHERE transfer_id=?",Integer.class,transfer));
        CholoKeyService.OwnerClaim replay=service.claimOwnerQr("owner-secret",transfer,participant,account,dynamicKey,125,"USD","DYNAMIC",dynamicHash,payload,expiry,"expired-ref","expired-"+transfer);
        assertEquals(decision,replay.decisionId());
        assertEquals(true,replay.replayed());
        assertThrows(JdbcCholoKeyService.OwnerClaimConflictException.class, () -> service.claimOwnerQr("owner-secret",transfer,participant,account,dynamicKey,125,"USD","DYNAMIC",dynamicHash,payload,expiry,"expired-ref","expired-"+transfer+"-changed"));
    }

    @Test @Transactional void expiredDynamicClaimWithMismatchedExpiryDoesNotPersistTerminalDecision() {
        UUID dynamicKey=UUID.randomUUID(), payload=UUID.randomUUID(), transfer=UUID.randomUUID();
        Instant expiry=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS).minusSeconds(1);
        when(directory.get(dynamicKey)).thenReturn(new CholoKeyDirectoryClient.DirectoryEntry(dynamicKey,UUID.randomUUID(),participant,"RANDOM","dynamic",account.toString(),"PERSONAL","ACTIVE",1));
        jdbc.update("INSERT INTO public_cholokey_qr_dynamic(payload_id,key_id,payload_hash,amount_minor,reference,expires_at) VALUES (?,?,?,?,?,?)",payload,dynamicKey,dynamicHash,125,"expired-ref",java.sql.Timestamp.from(expiry));

        assertThrows(JdbcCholoKeyService.OwnerClaimConflictException.class, () -> service.claimOwnerQr("owner-secret",transfer,participant,account,dynamicKey,125,"USD","DYNAMIC",dynamicHash,payload,expiry.minusSeconds(1),"expired-ref","expired-"+transfer));

        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qr_owner_claim_rejection WHERE transfer_id=?",Integer.class,transfer));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qr_owner_claim WHERE transfer_id=?",Integer.class,transfer));
    }

    @Test void dynamicClaimRejectsSameKeyDifferentTransferAndPreservesExactReplay() {
        UUID dynamicKey=UUID.randomUUID(), payload=UUID.randomUUID(), first=UUID.randomUUID();
        Instant expiry=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS).plusSeconds(3600);
        when(directory.get(dynamicKey)).thenReturn(new CholoKeyDirectoryClient.DirectoryEntry(dynamicKey,UUID.randomUUID(),participant,"RANDOM","dynamic",account.toString(),"PERSONAL","ACTIVE",1));
        jdbc.update("INSERT INTO public_cholokey_qr_dynamic(payload_id,key_id,payload_hash,amount_minor,reference,expires_at) VALUES (?,?,?,?,?,?)",payload,dynamicKey,dynamicHash,125,"ref",java.sql.Timestamp.from(expiry));
        service.claimOwnerQr("owner-secret",first,participant,account,dynamicKey,125,"USD","DYNAMIC",dynamicHash,payload,expiry,"ref","same-key");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM public_cholokey_qr_dynamic WHERE payload_id=? AND consumed_at IS NOT NULL", Integer.class, payload));
        CholoKeyService.OwnerClaim replay=service.claimOwnerQr("owner-secret",first,participant,account,dynamicKey,125,"USD","DYNAMIC",dynamicHash,payload,expiry,"ref","same-key");
        assertEquals(true,replay.replayed());
        assertThrows(JdbcCholoKeyService.OwnerClaimConflictException.class,()->service.claimOwnerQr("owner-secret",UUID.randomUUID(),participant,account,dynamicKey,125,"USD","DYNAMIC",dynamicHash,payload,expiry,"ref","same-key"));
        assertThrows(JdbcCholoKeyService.OwnerClaimConflictException.class,()->service.claimOwnerQr("owner-secret",first,participant,account,dynamicKey,126,"USD","DYNAMIC",dynamicHash,payload,expiry,"ref","same-key"));
    }
}
