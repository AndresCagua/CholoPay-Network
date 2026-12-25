package com.cholopay.bankcore.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import com.cholopay.bankcore.service.InterNetworkTransferService.OrderRequest;

@Service
public class JdbcCholoKeyService implements CholoKeyService {
    private final JdbcTemplate jdbc; private final CholoKeyDirectoryClient directory; private final ObjectMapper mapper;
    private final InterNetworkTransferService transfers;
    public JdbcCholoKeyService(JdbcTemplate jdbc, CholoKeyDirectoryClient directory, ObjectMapper mapper,
                               InterNetworkTransferService transfers) {
        this.jdbc=jdbc; this.directory=directory; this.mapper=mapper; this.transfers=transfers;
    }
    private void own(String participant, String token, UUID account) {
        if (token == null || token.isBlank()) throw new SecurityException();
        Integer count=jdbc.queryForObject("SELECT COUNT(*) FROM ledger_account a JOIN public_customer c ON c.id=a.customer_id WHERE a.id=? AND c.participant_id=? AND c.api_token_hash=?",Integer.class,account,participant,JdbcPublicAccountService.hashToken(token));
        if (count == null || count == 0) throw new SecurityException();
    }
    private CholoKeyDirectoryClient.DirectoryEntry owned(String participant, UUID participantUuid, String token, UUID keyId) {
        CholoKeyDirectoryClient.DirectoryEntry key=directory.get(keyId); if (!participantUuid.equals(key.participantId())) throw new SecurityException();
        own(participant,token,UUID.fromString(key.accountRef())); return key;
    }
    @Override @Transactional public Key create(String participant, UUID participantUuid, UUID network, String token, UUID account, String type, String value, String kind, String idempotency) {
        own(participant,token,account); if (!directory.configured() || network==null || participantUuid==null) throw new IllegalStateException("la configuración del directorio no está disponible");
        var key=directory.create(UUID.randomUUID(),network,participantUuid,type,value,account.toString(),kind==null?"PERSONAL":kind,idempotency);
        return key(key);
    }
    @Override public Key get(String participant, UUID participantUuid, String token, UUID keyId) { return key(owned(participant,participantUuid,token,keyId)); }
    @Override public void transition(String participant, UUID participantUuid, String token, UUID keyId, String action, String idempotency) { var key=owned(participant,participantUuid,token,keyId); directory.transition(keyId,participantUuid,key.accountRef(),action,idempotency); }
    private Key key(CholoKeyDirectoryClient.DirectoryEntry k){ return new Key(k.keyId(),k.keyType(),k.keyValue(),UUID.fromString(k.accountRef()),k.accountKind(),k.status(),k.version()); }
    private String encode(Map<String,Object> payload) { try { return "cholokey.qr.v1."+Base64.getUrlEncoder().withoutPadding().encodeToString(mapper.writeValueAsBytes(payload)); } catch(Exception e){throw new IllegalStateException(e);} }
    @Override @Transactional public String staticQr(String p, UUID pu, String t, UUID id) { var k=owned(p,pu,t,id); if (!"ACTIVE".equals(k.status())) throw new SecurityException(); String payload=encode(Map.of("version","1","kind","STATIC","synthetic",true,"key_id",k.keyId(),"key_type",k.keyType())); jdbc.update("INSERT INTO public_cholokey_qr_static(payload_hash,key_id) VALUES (?,?) ON CONFLICT (payload_hash) DO NOTHING",hash(payload),k.keyId()); return payload; }
    @Override @Transactional public String dynamicQr(String p, UUID pu, String t, UUID id, long amount, String ref, Instant exp) { var k=owned(p,pu,t,id); if (!"ACTIVE".equals(k.status())) throw new SecurityException(); if(amount<=0||ref==null||ref.isBlank()||ref.length()>160||exp==null||!exp.isAfter(Instant.now())) throw new IllegalArgumentException("el importe, referencia y expiración del QR dinámico no son válidos"); UUID payload=UUID.randomUUID(); String encoded=encode(Map.of("version","1","kind","DYNAMIC","synthetic",true,"payload_id",payload,"key_id",k.keyId(),"amount_minor",amount,"reference",ref,"expires_at",exp.toString())); jdbc.update("INSERT INTO public_cholokey_qr_dynamic(payload_id,key_id,payload_hash,amount_minor,reference,expires_at) VALUES (?,?,?,?,?,?)",payload,k.keyId(),hash(encoded),amount,ref,java.sql.Timestamp.from(exp)); return encoded; }
    @Override @Transactional public PaymentResult payQr(String participant, UUID participantUuid, UUID sourceNetwork,
                                                       String customerToken, UUID sourceAccountId, String payload,
                                                       Long requestedAmount, String idempotencyKey) {
        if (participant == null || participant.isBlank() || participantUuid == null || sourceNetwork == null)
            throw new IllegalArgumentException("la configuración bancaria no está disponible");
        if (idempotencyKey == null || idempotencyKey.isBlank()) throw new IllegalArgumentException("se requiere la clave de idempotencia");
        own(participant, customerToken, sourceAccountId);
        ParsedQr qr = parsePaymentQr(payload);
        CholoKeyDirectoryClient.DirectoryEntry receiver;
        try { receiver = directory.get(qr.keyId()); }
        catch (CholoKeyDirectoryClient.DirectoryException unavailable) { throw unavailable; }
        if (receiver == null || receiver.networkId() == null || receiver.participantId() == null
                || receiver.accountRef() == null || !"ACTIVE".equals(receiver.status()))
            throw new PaymentException(409, "qr_unavailable", "la clave receptora no está disponible");
        UUID destinationAccount;
        try { destinationAccount = UUID.fromString(receiver.accountRef()); }
        catch (IllegalArgumentException invalid) { throw new PaymentException(409, "qr_unavailable", "la cuenta receptora no está disponible"); }
        if (sourceAccountId.equals(destinationAccount))
            throw new PaymentException(400, "invalid_request", "la cuenta de origen y destino deben ser distintas");

        String internalKey = "public-qr:" + hash(participant + ":" + JdbcPublicAccountService.hashToken(customerToken) + ":" + idempotencyKey);
        long amount;
        String reference;
        if ("STATIC".equals(qr.kind())) {
            if (requestedAmount == null || requestedAmount <= 0)
                throw new PaymentException(400, "amount_required", "el importe positivo es obligatorio para un QR estático");
            Integer known = jdbc.queryForObject("SELECT COUNT(*) FROM public_cholokey_qr_static WHERE payload_hash=? AND key_id=?",
                    Integer.class, hash(payload), qr.keyId());
            if (known == null || known != 1) throw invalidQr();
            amount = requestedAmount;
            reference = null;
        } else {
            if (requestedAmount != null && requestedAmount.longValue() != qr.amountMinor())
                throw new PaymentException(400, "amount_mismatch", "el importe no coincide con el QR dinámico");
            DynamicQr stored = jdbc.query("SELECT key_id, amount_minor, reference, expires_at, consumed_at, consumed_by_idempotency_key "
                            + "FROM public_cholokey_qr_dynamic WHERE payload_id=? AND key_id=? AND payload_hash=? FOR UPDATE",
                    (rs, row) -> new DynamicQr(rs.getObject("key_id", UUID.class), rs.getLong("amount_minor"),
                            rs.getString("reference"), rs.getTimestamp("expires_at").toInstant(),
                            rs.getTimestamp("consumed_at"), rs.getString("consumed_by_idempotency_key")),
                    qr.payloadId(), qr.keyId(), hash(payload)).stream().findFirst().orElse(null);
            if (stored == null || stored.amountMinor() != qr.amountMinor() || !stored.reference().equals(qr.reference()))
                throw invalidQr();
            Instant now = Instant.now();
            if (!qr.expiresAt().isAfter(now) || !stored.expiresAt().isAfter(now))
                throw new PaymentException(409, "payload_expired", "el QR dinámico expiró");
            if (stored.consumedAt() != null && !internalKey.equals(stored.consumedByIdempotencyKey()))
                throw new PaymentException(409, "payload_repeated", "el QR dinámico ya fue utilizado");
            if (stored.consumedAt() == null) {
                int changed = jdbc.update("UPDATE public_cholokey_qr_dynamic SET consumed_at=CURRENT_TIMESTAMP, consumed_by_idempotency_key=? "
                                + "WHERE payload_id=? AND consumed_at IS NULL AND expires_at>?",
                        internalKey, qr.payloadId(), java.sql.Timestamp.from(now));
                if (changed != 1) throw new PaymentException(409, "payload_repeated", "el QR dinámico ya fue utilizado");
            }
            amount = stored.amountMinor();
            reference = stored.reference();
        }

        UUID correlation = UUID.nameUUIDFromBytes(("cholokey-qr-correlation:" + internalKey).getBytes(StandardCharsets.UTF_8));
        UUID causation = UUID.nameUUIDFromBytes(("cholokey-qr-causation:" + internalKey).getBytes(StandardCharsets.UTF_8));
        String trace = "qr-" + hash(internalKey);
        try {
            var result = transfers.order(new OrderRequest(sourceAccountId, destinationAccount, participantUuid,
                    receiver.participantId(), sourceNetwork, receiver.networkId(), amount, "USD", internalKey,
                    correlation, causation, trace, Instant.now()));
            return new PaymentResult(result.transferId(), result.eventId(), result.state(), amount, "USD", reference);
        } catch (InternalTransferService.IdempotencyConflictException conflict) {
            throw new PaymentException(409, "idempotency_conflict", conflict.getMessage());
        } catch (IllegalStateException failure) {
            if (failure.getMessage() != null && failure.getMessage().contains("fondos disponibles insuficientes"))
                throw new PaymentException(422, "insufficient_funds", failure.getMessage());
            throw failure;
        }
    }

    private ParsedQr parsePaymentQr(String payload) {
        if (payload == null || !payload.startsWith("cholokey.qr.v1.")) throw invalidQr();
        try {
            JsonNode n = mapper.readTree(Base64.getUrlDecoder().decode(payload.substring(15)));
            if (!"1".equals(n.path("version").asText()) || !n.path("synthetic").asBoolean(false)) throw invalidQr();
            String kind = n.path("kind").asText();
            UUID keyId = UUID.fromString(n.path("key_id").asText());
            if ("STATIC".equals(kind)) return new ParsedQr(kind, null, keyId, 0, null, null);
            if (!"DYNAMIC".equals(kind)) throw invalidQr();
            UUID payloadId = UUID.fromString(n.path("payload_id").asText());
            long amount = n.path("amount_minor").asLong(0);
            String reference = n.path("reference").asText(null);
            Instant expiresAt = Instant.parse(n.path("expires_at").asText());
            if (amount <= 0 || reference == null || reference.isBlank() || reference.length() > 160) throw invalidQr();
            return new ParsedQr(kind, payloadId, keyId, amount, reference, expiresAt);
        } catch (PaymentException invalid) {
            throw invalid;
        } catch (Exception invalid) {
            throw invalidQr();
        }
    }

    private PaymentException invalidQr() {
        return new PaymentException(409, "qr_invalid", "el QR no es válido o ya no está disponible");
    }

    @Override @Transactional public Verification verifyQr(String payload) { try { if(payload==null||!payload.startsWith("cholokey.qr.v1.")) return new Verification(false,"payload_no_reconocido",null,0,null,null); JsonNode n=mapper.readTree(Base64.getUrlDecoder().decode(payload.substring(15))); UUID id=UUID.fromString(n.get("key_id").asText()); var key=directory.get(id); if(!"ACTIVE".equals(key.status())) return new Verification(false,"key_not_active",id,0,null,null); if(!"DYNAMIC".equals(n.get("kind").asText())) { Integer known=jdbc.queryForObject("SELECT COUNT(*) FROM public_cholokey_qr_static WHERE payload_hash=? AND key_id=?",Integer.class,hash(payload),id); return known != null && known == 1 ? new Verification(true,"static_synthetic",id,0,null,null) : new Verification(false,"payload_no_reconocido",id,0,null,null); } UUID pid=UUID.fromString(n.get("payload_id").asText()); Instant exp=Instant.parse(n.get("expires_at").asText()); if(!exp.isAfter(Instant.now())) return new Verification(false,"payload_expirado",id,0,null,exp); Integer available=jdbc.queryForObject("SELECT COUNT(*) FROM public_cholokey_qr_dynamic WHERE payload_id=? AND payload_hash=? AND consumed_at IS NULL AND expires_at>CURRENT_TIMESTAMP",Integer.class,pid,hash(payload)); if(available==null||available!=1) return new Verification(false,"payload_repetido",id,0,null,exp); return new Verification(true,"dynamic_synthetic",id,n.get("amount_minor").asLong(),n.get("reference").asText(),exp); } catch(Exception e){ return new Verification(false,"payload_no_reconocido",null,0,null,null); } }
    private record ParsedQr(String kind, UUID payloadId, UUID keyId, long amountMinor, String reference, Instant expiresAt) {}
    private record DynamicQr(UUID keyId, long amountMinor, String reference, Instant expiresAt, java.sql.Timestamp consumedAt, String consumedByIdempotencyKey) {}
    private String hash(String s){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
}
