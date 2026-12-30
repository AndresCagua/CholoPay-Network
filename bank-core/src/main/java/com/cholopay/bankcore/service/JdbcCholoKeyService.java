package com.cholopay.bankcore.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class JdbcCholoKeyService implements CholoKeyService {
    private final JdbcTemplate jdbc; private final CholoKeyDirectoryClient directory; private final ObjectMapper mapper;
    private final JdbcInternalTransferService localTransfers;
    private final JdbcQrReservationService qrReservations;
    private final JdbcQrInterbankWorkRepository interbankWork;
    private final QrOwnerPreviewClient ownerPreviews;
    private final boolean qrReservationsEnabled; private final String qrOwnerClaimToken;
    public JdbcCholoKeyService(JdbcTemplate jdbc, CholoKeyDirectoryClient directory, ObjectMapper mapper,
                               JdbcInternalTransferService localTransfers, JdbcQrReservationService qrReservations,
                               JdbcQrInterbankWorkRepository interbankWork,
                               @Value("${cholopay.qr-reservations-enabled:false}") boolean qrReservationsEnabled,
                               @Value("${QR_OWNER_CLAIM_TOKEN:}") String qrOwnerClaimToken) {
        this(jdbc,directory,mapper,localTransfers,qrReservations,interbankWork,null,qrReservationsEnabled,qrOwnerClaimToken);
    }
    @Autowired
    public JdbcCholoKeyService(JdbcTemplate jdbc, CholoKeyDirectoryClient directory, ObjectMapper mapper,
                               JdbcInternalTransferService localTransfers, JdbcQrReservationService qrReservations,
                               JdbcQrInterbankWorkRepository interbankWork, QrOwnerPreviewClient ownerPreviews,
                               @Value("${cholopay.qr-reservations-enabled:false}") boolean qrReservationsEnabled,
                               @Value("${QR_OWNER_CLAIM_TOKEN:}") String qrOwnerClaimToken) {
        this.jdbc=jdbc; this.directory=directory; this.mapper=mapper; this.localTransfers=localTransfers;
        this.qrReservations=qrReservations; this.interbankWork=interbankWork; this.ownerPreviews=ownerPreviews;
        this.qrReservationsEnabled=qrReservationsEnabled; this.qrOwnerClaimToken=qrOwnerClaimToken==null?"":qrOwnerClaimToken;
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
    @Override @Transactional public String dynamicQr(String p, UUID pu, String t, UUID id, long amount, String ref, Instant exp) { var k=owned(p,pu,t,id); if (!"ACTIVE".equals(k.status())) throw new SecurityException(); Instant canonicalExpiry=exp==null?null:exp.truncatedTo(ChronoUnit.MICROS); if(amount<=0||ref==null||ref.isBlank()||ref.length()>160||canonicalExpiry==null||!canonicalExpiry.isAfter(Instant.now())) throw new IllegalArgumentException("el importe, referencia y expiración del QR dinámico no son válidos"); UUID payload=UUID.randomUUID(); String encoded=encode(Map.of("version","1","kind","DYNAMIC","synthetic",true,"payload_id",payload,"key_id",k.keyId(),"amount_minor",amount,"reference",ref,"expires_at",canonicalExpiry.toString())); jdbc.update("INSERT INTO public_cholokey_qr_dynamic(payload_id,key_id,payload_hash,amount_minor,reference,expires_at) VALUES (?,?,?,?,?,?)",payload,k.keyId(),hash(encoded),amount,ref,java.sql.Timestamp.from(canonicalExpiry)); return encoded; }
    @Override @Transactional public PaymentResult payQr(String participant, UUID participantUuid, UUID sourceNetwork,
                                                       String customerToken, UUID sourceAccountId, String payload,
                                                       Long requestedAmount, String idempotencyKey) {
        if (participant == null || participant.isBlank() || participantUuid == null || sourceNetwork == null)
            throw new IllegalArgumentException("la configuración bancaria no está disponible");
        if (idempotencyKey == null || idempotencyKey.isBlank()) throw new IllegalArgumentException("se requiere la clave de idempotencia");
        own(participant, customerToken, sourceAccountId);
        UUID customerId = jdbc.query("SELECT id FROM public_customer WHERE participant_id=? AND api_token_hash=?",
                (rs, row) -> rs.getObject(1, UUID.class), participant,
                JdbcPublicAccountService.hashToken(customerToken)).stream().findFirst().orElseThrow(SecurityException::new);
        return payQrForCustomer(participant, participantUuid, sourceNetwork, customerId, sourceAccountId, payload, requestedAmount, idempotencyKey);
    }

    @Override @Transactional public PaymentResult payQrForCustomer(String participant, UUID participantUuid, UUID sourceNetwork,
                                                       UUID customerId, UUID sourceAccountId, String payload,
                                                       Long requestedAmount, String idempotencyKey) {
        if (participant == null || participant.isBlank() || participantUuid == null || sourceNetwork == null)
            throw new IllegalArgumentException("la configuración bancaria no está disponible");
        if (idempotencyKey == null || idempotencyKey.isBlank()) throw new IllegalArgumentException("se requiere la clave de idempotencia");
        if (customerId == null) throw new SecurityException();
        String legacyNamespace = jdbc.query("SELECT c.api_token_hash FROM public_customer c JOIN ledger_account a ON a.customer_id=c.id "
                        + "WHERE c.participant_id=? AND c.id=? AND a.id=? AND a.participant_id=?",
                (rs, row) -> rs.getString(1), participant, customerId, sourceAccountId, participant)
                .stream().findFirst().orElseThrow(SecurityException::new);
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
        boolean localOwner = participantUuid.equals(receiver.participantId());
        // Preserve the historical namespace, including replays created before OIDC.
        // This is the stored legacy token hash, never the current OIDC access token.
        String internalKey = "public-qr:" + hash(participant + ":" + legacyNamespace + ":" + idempotencyKey);
        UUID transferId = stableUuid("cholokey-qr-transfer:" + internalKey);
        if (localOwner && !sourceNetwork.equals(receiver.networkId()))
            throw new PaymentException(409, "qr_unavailable", "la clave receptora no corresponde al banco propietario");
        if (!localOwner) {
            if (!qrReservationsEnabled)
                throw new PaymentException(503, "interbank_qr_unavailable", "el pago interbancario QR no está disponible");
            if ("DYNAMIC".equals(qr.kind()) && interbankWork.find(transferId) == null
                    && !qr.expiresAt().isAfter(Instant.now()))
                throw new PaymentException(409, "payload_expired", "el QR dinámico expiró");
            try { qrReservations.requireInterbankClearingAccount(participant, sourceAccountId); }
            catch (IllegalStateException unavailable) {
                throw new PaymentException(503, "interbank_qr_unavailable", "el pago interbancario QR no está configurado");
            }
        }

        long amount;
        String reference;
        if ("STATIC".equals(qr.kind())) {
            if (requestedAmount == null || requestedAmount <= 0)
                throw new PaymentException(400, "amount_required", "el importe positivo es obligatorio para un QR estático");
            if (localOwner) {
                Integer known = jdbc.queryForObject("SELECT COUNT(*) FROM public_cholokey_qr_static WHERE payload_hash=? AND key_id=?",
                        Integer.class, hash(payload), qr.keyId());
                if (known == null || known != 1) throw invalidQr();
            }
            if (!localOwner && "STATIC".equals(qr.kind()) && interbankWork.find(transferId) == null) {
                try {
                    if (ownerPreviews == null) throw new QrOwnerPreviewClient.PreviewUnavailableException();
                    CholoKeyService.Preview ownerPreview = ownerPreviews.preview(receiver.participantId(), qr.keyId(), payload);
                    if (ownerPreview == null || !"STATIC".equals(ownerPreview.kind())) throw invalidQr();
                } catch (QrOwnerPreviewClient.OwnerQrRejectedException rejected) {
                    throw invalidQr();
                } catch (QrOwnerPreviewClient.PreviewUnavailableException unavailable) {
                    throw new PaymentException(503, "preview_unavailable", "la validación del QR no está disponible");
                }
            }
            amount = requestedAmount;
            reference = null;
        } else {
            if (requestedAmount != null && requestedAmount.longValue() != qr.amountMinor())
                throw new PaymentException(400, "amount_mismatch", "el importe no coincide con el QR dinámico");
            if (!localOwner) {
                // The owner bank is the sole QR authority. Do not read or consume a
                // remote payload in the payer database before durable reservation/work.
                amount = qr.amountMinor(); reference = qr.reference();
            } else {
                DynamicQr stored = jdbc.query("SELECT key_id, amount_minor, reference, expires_at, consumed_at, consumed_by_idempotency_key "
                                + "FROM public_cholokey_qr_dynamic WHERE payload_id=? AND key_id=? AND payload_hash=? FOR UPDATE",
                        (rs, row) -> new DynamicQr(rs.getObject("key_id", UUID.class), rs.getLong("amount_minor"), rs.getString("reference"), rs.getTimestamp("expires_at").toInstant(), rs.getTimestamp("consumed_at"), rs.getString("consumed_by_idempotency_key")), qr.payloadId(), qr.keyId(), hash(payload)).stream().findFirst().orElse(null);
                if (stored == null || stored.amountMinor() != qr.amountMinor() || !stored.reference().equals(qr.reference())) throw invalidQr();
                Instant now = Instant.now(); boolean replay = stored.consumedAt() != null;
                if (replay && !internalKey.equals(stored.consumedByIdempotencyKey())) throw new PaymentException(409, "payload_repeated", "el QR dinámico ya fue utilizado");
                if (!replay) {
                    if (!qr.expiresAt().isAfter(now) || !stored.expiresAt().isAfter(now)) throw new PaymentException(409, "payload_expired", "el QR dinámico expiró");
                    if (jdbc.update("UPDATE public_cholokey_qr_dynamic SET consumed_at=CURRENT_TIMESTAMP, consumed_by_idempotency_key=? WHERE payload_id=? AND consumed_at IS NULL AND expires_at>?", internalKey, qr.payloadId(), java.sql.Timestamp.from(now)) != 1) throw new PaymentException(409, "payload_repeated", "el QR dinámico ya fue utilizado");
                }
                amount = stored.amountMinor(); reference = stored.reference();
            }
        }

        UUID correlation = UUID.nameUUIDFromBytes(("cholokey-qr-correlation:" + internalKey).getBytes(StandardCharsets.UTF_8));
        String paymentFingerprint = hash(JdbcQrReservationService.PROTOCOL_VERSION + "|" + sourceAccountId + "|"
                + receiver.participantId() + "|" + receiver.networkId() + "|" + qr.keyId() + "|" + hash(payload)
                + "|" + destinationAccount + "|" + amount + "|USD|" + String.valueOf(reference) + "|" + String.valueOf(qr.expiresAt()));
        try {
            if (localOwner) {
                UUID remoteTransferId = stableUuid("cholokey-qr-transfer:" + internalKey);
                Integer remoteOperation = jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=? AND operation_type='RESERVE'", Integer.class, remoteTransferId);
                if (remoteOperation != null && remoteOperation > 0)
                    throw new PaymentException(409, "idempotency_conflict", "la clave de idempotencia ya pertenece a un pago interbancario");
                var journal = localTransfers.transferQrLocalForCustomer(participant, customerId, sourceAccountId,
                        destinationAccount, amount, "USD", internalKey, correlation, paymentFingerprint);
                return new PaymentResult(journal.transactionId(), journal.id(), null, "COMPLETED", amount, "USD", reference);
            }
            Integer localJournal = jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE idempotency_key=?", Integer.class, internalKey);
            if (localJournal != null && localJournal > 0)
                throw new PaymentException(409, "idempotency_conflict", "la clave de idempotencia ya pertenece a un pago local");
            qrReservations.reserveForCustomer(participant, participantUuid, customerId, transferId, sourceAccountId,
                    amount, "USD", JdbcQrReservationService.PROTOCOL_VERSION, paymentFingerprint, internalKey);
            JdbcQrInterbankWorkRepository.Work work = interbankWork.enqueue(
                    new JdbcQrInterbankWorkRepository.WorkRequest(transferId, internalKey, participantUuid, sourceAccountId,
                            receiver.participantId(), destinationAccount, amount, "USD", JdbcQrReservationService.PROTOCOL_VERSION,
                            paymentFingerprint, correlation, reference, qr.kind(), hash(payload), qr.keyId(), qr.payloadId(), qr.expiresAt(), qr.reference()));
            return new PaymentResult(transferId, work.bankJournalId(), work.eventId(), paymentState(work), amount, "USD", reference);
        } catch (InternalTransferService.IdempotencyConflictException | JdbcQrReservationService.IdempotencyConflictException conflict) {
            throw new PaymentException(409, "idempotency_conflict", conflict.getMessage());
        } catch (JdbcQrReservationService.InsufficientFundsException insufficient) {
            throw new PaymentException(422, "insufficient_funds", insufficient.getMessage());
        } catch (JdbcInternalTransferService.QrDestinationUnavailableException unavailable) {
            throw new PaymentException(409, "qr_unavailable", unavailable.getMessage());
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

    private UUID stableUuid(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private String paymentState(JdbcQrInterbankWorkRepository.Work work) {
        return switch (work.status()) {
            case "CAPTURED" -> "COMPLETED";
            case "RELEASED" -> "REJECTED";
            case "RECONCILIATION_REQUIRED" -> "UNKNOWN_PENDING_RECONCILIATION";
            default -> "PENDING";
        };
    }

    @Override @Transactional public CholoKeyService.OwnerClaim claimOwnerQr(String ownerToken, UUID transferId, UUID destinationParticipantId, UUID destinationAccountId, UUID requestedKeyId, long amountMinor,
                                                                               String currency, String kind, String payloadHash, UUID payloadId, Instant expiresAt,
                                                                               String reference, String idempotencyKey) {
        if (!ownerCredentialMatches(ownerToken)) throw new SecurityException("la autenticación del propietario QR no es válida");
        if (transferId == null || transferId.equals(new UUID(0,0)) || destinationParticipantId == null || destinationAccountId == null || amountMinor <= 0 || !"USD".equals(currency)
                || requestedKeyId == null || payloadHash == null || !payloadHash.matches("[0-9a-f]{64}") || idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 160)
            throw new IllegalArgumentException("identidad de claim QR inválida");
        if (!"STATIC".equals(kind) && !"DYNAMIC".equals(kind)) throw new IllegalArgumentException("tipo de QR inválido");
        jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) connection -> {
            try (var statement=connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtext(?))")) {
                statement.setString(1,"qr-owner-claim:"+transferId); try (var ignored=statement.executeQuery()) { }
                statement.setString(1,"qr-owner-idempotency:"+idempotencyKey); try (var ignored=statement.executeQuery()) { }
                if ("DYNAMIC".equals(kind)) { statement.setString(1,"qr-owner-payload:"+payloadHash); try (var ignored=statement.executeQuery()) { } }
            } return null;
        });
        var existing=jdbc.query("SELECT transfer_id,idempotency_key,destination_participant_id,destination_account_id,key_id,kind,payload_hash,payload_id,expires_at,amount_minor,currency,reference FROM qr_owner_claim WHERE transfer_id=? OR idempotency_key=? ORDER BY transfer_id FOR UPDATE",
                (rs,row)->new OwnerClaimRow(rs.getObject(1,UUID.class),rs.getString(2),rs.getObject(3,UUID.class),rs.getObject(4,UUID.class),rs.getObject(5,UUID.class),rs.getString(6),rs.getString(7),rs.getObject(8,UUID.class),rs.getTimestamp(9)==null?null:rs.getTimestamp(9).toInstant(),rs.getLong(10),rs.getString(11),rs.getString(12)),transferId,idempotencyKey);
        if (!existing.isEmpty()) {
            OwnerClaimRow row=existing.get(0);
            if (!row.matches(transferId,idempotencyKey,destinationParticipantId,destinationAccountId,requestedKeyId,kind,payloadHash,payloadId,expiresAt,amountMinor,currency,reference)) throw new OwnerClaimConflictException();
            return row.result(true);
        }
        var rejected=ownerClaimRejections(transferId,idempotencyKey);
        if (!rejected.isEmpty()) {
            OwnerClaimRejectionRow row=rejected.get(0);
            if (!row.matches(transferId,idempotencyKey,destinationParticipantId,destinationAccountId,requestedKeyId,kind,payloadHash,payloadId,expiresAt,amountMinor,currency,reference)) throw new OwnerClaimConflictException();
            return row.result(true);
        }
        UUID keyId; long storedAmount; String storedReference; Instant storedExpiry; boolean expiredDynamic=false;
        if ("STATIC".equals(kind)) {
            var rows=jdbc.query("SELECT key_id FROM public_cholokey_qr_static WHERE payload_hash=? FOR SHARE",(rs,row)->rs.getObject(1,UUID.class),payloadHash);
            if (rows.isEmpty()) throw new IllegalArgumentException("QR propietario no encontrado");
            keyId=rows.get(0); storedAmount=amountMinor; storedReference=null; storedExpiry=null;
        } else {
            if (payloadId == null || expiresAt == null || reference == null || reference.isBlank()) throw new IllegalArgumentException("identidad QR dinámica incompleta");
            var rows=jdbc.query("SELECT key_id,amount_minor,reference,expires_at,consumed_by_idempotency_key FROM public_cholokey_qr_dynamic WHERE payload_id=? AND payload_hash=? FOR UPDATE",
                    (rs,row)->new Object[]{rs.getObject(1,UUID.class),rs.getLong(2),rs.getString(3),rs.getTimestamp(4).toInstant(),rs.getString(5)},payloadId,payloadHash);
            if (rows.isEmpty()) throw new IllegalArgumentException("QR propietario no encontrado");
            Object[] row=rows.get(0); keyId=(UUID)row[0]; storedAmount=(Long)row[1]; storedReference=(String)row[2]; storedExpiry=(Instant)row[3];
            if (row[4] != null) throw new OwnerClaimConflictException();
            if (!storedExpiry.equals(expiresAt)) throw new OwnerClaimConflictException();
            expiredDynamic=!storedExpiry.isAfter(Instant.now());
        }
        var key=directory.get(keyId);
        if (key == null || !requestedKeyId.equals(keyId) || (!expiredDynamic && !"ACTIVE".equals(key.status())) || !destinationParticipantId.equals(key.participantId()) || !destinationAccountId.toString().equals(key.accountRef())
                || storedAmount != amountMinor || !java.util.Objects.equals(storedReference,reference) || (storedExpiry == null ? expiresAt != null : !storedExpiry.equals(expiresAt)))
            throw new SecurityException("claim QR no pertenece al banco propietario");
        if (expiredDynamic) {
            UUID decisionId=stableUuid("qr-owner-expiry:"+transferId+":"+idempotencyKey+":"+payloadHash);
            String authorizationReference="qr-owner-expired:"+decisionId;
            int inserted=jdbc.update("INSERT INTO qr_owner_claim_rejection(transfer_id,idempotency_key,destination_participant_id,destination_account_id,key_id,kind,payload_hash,payload_id,expires_at,amount_minor,currency,reference,decision_id,authorization_reference) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING",
                    transferId,idempotencyKey,destinationParticipantId,destinationAccountId,keyId,kind,payloadHash,payloadId,java.sql.Timestamp.from(storedExpiry),storedAmount,currency,storedReference,decisionId,authorizationReference);
            if (inserted==0) {
                var concurrent=ownerClaimRejections(transferId,idempotencyKey);
                if (concurrent.isEmpty()) throw new OwnerClaimConflictException();
                OwnerClaimRejectionRow row=concurrent.get(0);
                if (!row.matches(transferId,idempotencyKey,destinationParticipantId,destinationAccountId,requestedKeyId,kind,payloadHash,payloadId,expiresAt,amountMinor,currency,reference)) throw new OwnerClaimConflictException();
                return row.result(true);
            }
            return new CholoKeyService.OwnerClaim(transferId,idempotencyKey,destinationParticipantId,destinationAccountId,keyId,kind,payloadHash,payloadId,storedExpiry,storedAmount,currency,storedReference,false,"REJECTED_TERMINAL_EVIDENCE",decisionId,authorizationReference);
        }
        try {
            jdbc.update("INSERT INTO qr_owner_claim(transfer_id,idempotency_key,destination_participant_id,destination_account_id,key_id,kind,payload_hash,payload_id,expires_at,amount_minor,currency,reference) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    transferId,idempotencyKey,destinationParticipantId,destinationAccountId,keyId,kind,payloadHash,payloadId,storedExpiry==null?null:java.sql.Timestamp.from(storedExpiry),storedAmount,currency,storedReference);
            if ("DYNAMIC".equals(kind) && jdbc.update("UPDATE public_cholokey_qr_dynamic SET consumed_at=CURRENT_TIMESTAMP, consumed_by_idempotency_key=? WHERE payload_id=? AND consumed_at IS NULL",idempotencyKey,payloadId) != 1) throw new OwnerClaimConflictException();
        } catch (org.springframework.dao.DuplicateKeyException conflict) { throw new OwnerClaimConflictException(); }
        return new CholoKeyService.OwnerClaim(transferId,idempotencyKey,destinationParticipantId,destinationAccountId,keyId,kind,payloadHash,payloadId,storedExpiry,storedAmount,currency,storedReference,false);
    }
    private boolean ownerCredentialMatches(String provided) {
        if (qrOwnerClaimToken.isBlank() || provided == null) return false;
        return MessageDigest.isEqual(provided.getBytes(StandardCharsets.UTF_8), qrOwnerClaimToken.getBytes(StandardCharsets.UTF_8));
    }
    private List<OwnerClaimRejectionRow> ownerClaimRejections(UUID transferId,String idempotencyKey) {
        return jdbc.query("SELECT transfer_id,idempotency_key,destination_participant_id,destination_account_id,key_id,kind,payload_hash,payload_id,expires_at,amount_minor,currency,reference,decision_id,authorization_reference FROM qr_owner_claim_rejection WHERE transfer_id=? OR idempotency_key=? ORDER BY transfer_id FOR UPDATE",
                (rs,row)->new OwnerClaimRejectionRow(rs.getObject(1,UUID.class),rs.getString(2),rs.getObject(3,UUID.class),rs.getObject(4,UUID.class),rs.getObject(5,UUID.class),rs.getString(6),rs.getString(7),rs.getObject(8,UUID.class),rs.getTimestamp(9).toInstant(),rs.getLong(10),rs.getString(11),rs.getString(12),rs.getObject(13,UUID.class),rs.getString(14)),transferId,idempotencyKey);
    }

    private record OwnerClaimRow(UUID transferId,String idempotencyKey,UUID destinationParticipantId,UUID destinationAccountId,UUID keyId,String kind,String payloadHash,UUID payloadId,Instant expiresAt,long amountMinor,String currency,String reference) {
        boolean matches(UUID t,String i,UUID dp,UUID da,UUID k,String qk,String ph,UUID pi,Instant ex,long a,String c,String r){return transferId.equals(t)&&idempotencyKey.equals(i)&&destinationParticipantId.equals(dp)&&destinationAccountId.equals(da)&&keyId.equals(k)&&kind.equals(qk)&&payloadHash.equals(ph)&&java.util.Objects.equals(payloadId,pi)&&java.util.Objects.equals(expiresAt,ex)&&amountMinor==a&&currency.equals(c)&&java.util.Objects.equals(reference,r);}
        CholoKeyService.OwnerClaim result(boolean replay){return new CholoKeyService.OwnerClaim(transferId,idempotencyKey,destinationParticipantId,destinationAccountId,keyId,kind,payloadHash,payloadId,expiresAt,amountMinor,currency,reference,replay);}
    }
    private record OwnerClaimRejectionRow(UUID transferId,String idempotencyKey,UUID destinationParticipantId,UUID destinationAccountId,UUID keyId,String kind,String payloadHash,UUID payloadId,Instant expiresAt,long amountMinor,String currency,String reference,UUID decisionId,String authorizationReference) {
        boolean matches(UUID t,String i,UUID dp,UUID da,UUID k,String qk,String ph,UUID pi,Instant ex,long a,String c,String r){return transferId.equals(t)&&idempotencyKey.equals(i)&&destinationParticipantId.equals(dp)&&destinationAccountId.equals(da)&&keyId.equals(k)&&kind.equals(qk)&&payloadHash.equals(ph)&&java.util.Objects.equals(payloadId,pi)&&java.util.Objects.equals(expiresAt,ex)&&amountMinor==a&&currency.equals(c)&&java.util.Objects.equals(reference,r);}
        CholoKeyService.OwnerClaim result(boolean replay){return new CholoKeyService.OwnerClaim(transferId,idempotencyKey,destinationParticipantId,destinationAccountId,keyId,kind,payloadHash,payloadId,expiresAt,amountMinor,currency,reference,replay,"REJECTED_TERMINAL_EVIDENCE",decisionId,authorizationReference);}
    }
    public static final class OwnerClaimConflictException extends IllegalStateException { }

    @Override @Transactional(readOnly=true) public Preview previewQr(String participant, UUID participantId, UUID customerId, String payload) {
        if (customerId==null || participant==null || participant.isBlank() || participantId==null) throw new SecurityException();
        UUID keyId=qrKeyLocator(payload);
        CholoKeyDirectoryClient.DirectoryEntry routed=directory.get(keyId);
        if (routed==null || routed.participantId()==null) throw new IllegalStateException("la autoridad QR no está disponible");
        if (!participantId.equals(routed.participantId()))
            return new Preview(routed.participantId(),null,keyId,hash(payload),null,null,null,null,null);

        Verification verified=verifyQrForPreview(payload);
        if (!verified.accepted() || !keyId.equals(verified.keyId())) throw new PreviewRejectedException();
        CholoKeyDirectoryClient.DirectoryEntry key=directory.get(keyId);
        if (key==null || key.accountRef()==null || key.keyValue()==null || !"ACTIVE".equals(key.status())) throw new PreviewRejectedException();
        String currency=ownerAccountCurrency(key,participant);
        Long amount="dynamic_synthetic".equals(verified.reason())?verified.amountMinor():null;
        return new Preview(participantId,participant,keyId,hash(payload),key.keyValue(),previewKind(verified.reason()),amount,currency,verified.reference());
    }
    @Override @Transactional(readOnly=true) public Preview ownerPreview(String participant, UUID participantId, String payload) {
        Verification verified=verifyQrForPreview(payload);
        if (!verified.accepted() || verified.keyId()==null) throw new PreviewRejectedException();
        CholoKeyDirectoryClient.DirectoryEntry key=directory.get(verified.keyId());
        if (key==null || !participantId.equals(key.participantId()) || key.accountRef()==null || key.keyValue()==null || !"ACTIVE".equals(key.status())) throw new PreviewRejectedException();
        String currency=ownerAccountCurrency(key,participant);
        Long amount="dynamic_synthetic".equals(verified.reason())?verified.amountMinor():null;
        return new Preview(participantId,participant,verified.keyId(),hash(payload),key.keyValue(),previewKind(verified.reason()),amount,currency,verified.reference());
    }
    private String ownerAccountCurrency(CholoKeyDirectoryClient.DirectoryEntry key,String participant) {
        try {
            String currency=jdbc.queryForObject("SELECT currency FROM ledger_account WHERE id=? AND participant_id=?",String.class,UUID.fromString(key.accountRef()),participant);
            if (currency==null || currency.isBlank()) throw new PreviewRejectedException();
            return currency;
        } catch (org.springframework.dao.EmptyResultDataAccessException missing) { throw new PreviewRejectedException(); }
          catch (IllegalArgumentException malformedAccount) { throw new PreviewRejectedException(); }
    }
    private UUID qrKeyLocator(String payload) {
        try {
            if (payload==null || !payload.startsWith("cholokey.qr.v1.")) throw new PreviewRejectedException();
            JsonNode root=mapper.readTree(Base64.getUrlDecoder().decode(payload.substring(15)));
            if (root==null || !root.isObject() || !root.path("key_id").isTextual()) throw new PreviewRejectedException();
            return UUID.fromString(root.path("key_id").asText());
        } catch (PreviewRejectedException e) { throw e; }
          catch (Exception malformed) { throw new PreviewRejectedException(); }
    }
    @Override @Transactional(readOnly=true) public Verification verifyQr(String payload) {
        try { return verifyQrForPreview(payload); }
        catch (Exception e) { return new Verification(false,"payload_no_reconocido",null,0,null,null); }
    }
    private Verification verifyQrForPreview(String payload) {
        if (payload==null || !payload.startsWith("cholokey.qr.v1.")) return new Verification(false,"payload_no_reconocido",null,0,null,null);
        JsonNode n;
        UUID id;
        try {
            n=mapper.readTree(Base64.getUrlDecoder().decode(payload.substring(15)));
            if (n==null || !n.isObject() || !n.path("key_id").isTextual()) return new Verification(false,"payload_no_reconocido",null,0,null,null);
            id=UUID.fromString(n.path("key_id").asText());
        } catch (Exception malformed) { return new Verification(false,"payload_no_reconocido",null,0,null,null); }
        var key=directory.get(id);
        if (key==null || !"ACTIVE".equals(key.status())) return new Verification(false,"key_not_active",id,0,null,null);
        if (!"DYNAMIC".equals(n.path("kind").asText())) {
            Integer known=jdbc.queryForObject("SELECT COUNT(*) FROM public_cholokey_qr_static WHERE payload_hash=? AND key_id=?",Integer.class,hash(payload),id);
            return known!=null && known==1 ? new Verification(true,"static_synthetic",id,0,null,null) : new Verification(false,"payload_no_reconocido",id,0,null,null);
        }
        UUID pid; Instant exp;
        try { pid=UUID.fromString(n.path("payload_id").asText()); exp=Instant.parse(n.path("expires_at").asText()); }
        catch (Exception malformed) { return new Verification(false,"payload_no_reconocido",id,0,null,null); }
        if (!exp.isAfter(Instant.now())) return new Verification(false,"payload_expirado",id,0,null,exp);
        Integer available=jdbc.queryForObject("SELECT COUNT(*) FROM public_cholokey_qr_dynamic WHERE payload_id=? AND payload_hash=? AND consumed_at IS NULL AND expires_at>CURRENT_TIMESTAMP",Integer.class,pid,hash(payload));
        if (available==null || available!=1) return new Verification(false,"payload_repetido",id,0,null,exp);
        JsonNode amount=n.get("amount_minor"), reference=n.get("reference");
        if (amount==null || reference==null) return new Verification(false,"payload_no_reconocido",id,0,null,exp);
        return new Verification(true,"dynamic_synthetic",id,amount.asLong(),reference.asText(),exp);
    }
    private String previewKind(String reason) { return "dynamic_synthetic".equals(reason) ? "DYNAMIC" : "STATIC"; }
    private record ParsedQr(String kind, UUID payloadId, UUID keyId, long amountMinor, String reference, Instant expiresAt) {}
    private record DynamicQr(UUID keyId, long amountMinor, String reference, Instant expiresAt, java.sql.Timestamp consumedAt, String consumedByIdempotencyKey) {}
    private String hash(String s){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
}
