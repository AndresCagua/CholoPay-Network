package com.cholopay.bankcore.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Service
public class QrInterbankRecoveryService {
    private final JdbcQrInterbankWorkRepository work; private final QrInterbankNetworkClient network; private final QrOwnerClaimClient owner; private final JdbcQrReservationService reservations; private final JdbcTemplate jdbc; private final ObjectMapper mapper; private final String participant;
    public QrInterbankRecoveryService(JdbcQrInterbankWorkRepository work, QrInterbankNetworkClient network, QrOwnerClaimClient owner, JdbcQrReservationService reservations, JdbcTemplate jdbc, ObjectMapper mapper, @Value("${cholopay.participant-id:}") String participant){this.work=work;this.network=network;this.owner=owner;this.reservations=reservations;this.jdbc=jdbc;this.mapper=mapper;this.participant=participant;}
    public void recoverOnce(){ if(!network.configured()) return; List<JdbcQrInterbankWorkRepository.LeasedWork> claimed=work.claimDue(Instant.now(),25,Duration.ofSeconds(30)); for(var item:claimed) process(item); }
    public void process(JdbcQrInterbankWorkRepository.LeasedWork item){
        try {
            network.claim(item);
            network.link(item);
            try {
                network.validating(item);
            } catch (RuntimeException transitionFailure) {
                if (processEvidenceAfterTransitionFailure(item)) return;
                throw transitionFailure;
            }
            JsonNode ownerClaim=owner.claim(item);
            if ("REJECTED_TERMINAL_EVIDENCE".equals(ownerClaim.path("status").asText())) {
                processOwnerRejection(item,ownerClaim);
                return;
            }
            validateOwnerClaim(item,ownerClaim);
            try {
                network.fundsReserved(item);
            } catch (RuntimeException transitionFailure) {
                if (processEvidenceAfterTransitionFailure(item)) return;
                throw transitionFailure;
            }
            try {
                network.ready(item);
            } catch (RuntimeException transitionFailure) {
                if (processEvidenceAfterTransitionFailure(item)) return;
                throw transitionFailure;
            }
            processEvidence(item, network.evidence(item));
        } catch(QrInterbankNetworkClient.NetworkException e){ work.retry(item,e.getMessage(),e.notFound ? false : isContractFailure(e)); }
          catch(IllegalArgumentException e){ work.retry(item,e.getMessage(),true); }
          catch(RuntimeException e){ work.retry(item,e.getMessage(),false); }
    }
    private void processOwnerRejection(JdbcQrInterbankWorkRepository.LeasedWork item, JsonNode claim) {
        UUID expectedDecision=uuid(claim,"decisionId");
        String expectedReference=claim.path("authorizationReference").asText("");
        if (expectedReference.isBlank()) throw new IllegalArgumentException("owner rejection reference is missing");
        JsonNode evidence=network.evidence(item);
        if (!"REJECTED_TERMINAL_EVIDENCE".equals(evidence.path("state").asText())
                || !"QR_OWNER_EXPIRY".equals(evidence.path("decision_source").asText())
                || !expectedDecision.toString().equals(evidence.path("decision_id").asText())
                || !expectedReference.equals(evidence.path("authorization_reference").asText()))
            throw new IllegalArgumentException("owner rejection evidence identity mismatch");
        processEvidence(item,evidence);
    }
    private void validateOwnerClaim(JdbcQrInterbankWorkRepository.LeasedWork w, JsonNode claim) {
        if (claim == null) throw new IllegalArgumentException("owner QR claim identity mismatch");
        String status=claim.path("status").asText("");
        if (status.isBlank()) status="CLAIMED";
        if (!"CLAIMED".equals(status) || !w.transferId().toString().equals(claim.path("transferId").asText())
                || !w.idempotencyKey().equals(claim.path("idempotencyKey").asText())
                || !w.destinationParticipantId().toString().equals(claim.path("destinationParticipantId").asText())
                || !w.destinationAccountId().toString().equals(claim.path("destinationAccountId").asText())
                || !w.qrKeyId().toString().equals(claim.path("keyId").asText())
                || w.amountMinor()!=claim.path("amountMinor").asLong(-1)
                || !w.currency().equals(claim.path("currency").asText()) || !w.qrKind().equals(claim.path("kind").asText())
                || !w.qrPayloadHash().equals(claim.path("payloadHash").asText())
                || !java.util.Objects.equals(w.qrPayloadId()==null?null:w.qrPayloadId().toString(), optionalText(claim,"payloadId"))
                || !java.util.Objects.equals(w.qrReference(), optionalText(claim,"reference"))
                || !sameInstant(w.qrExpiresAt(), optionalInstant(claim,"expiresAt")))
            throw new IllegalArgumentException("owner QR claim identity mismatch");
    }
    private String optionalText(JsonNode node,String field){ JsonNode value=node.get(field); return value==null || value.isNull() ? null : value.isTextual() ? value.asText() : "__invalid__"; }
    private Instant optionalInstant(JsonNode node,String field){ String value=optionalText(node,field); return value==null?null:parseInstant(value); }
    private Instant parseInstant(String value){try{return value==null||value.isBlank()?null:Instant.parse(value);}catch(Exception e){throw new IllegalArgumentException("invalid owner QR expiry");}}
    private boolean sameInstant(Instant a, Instant b){return a==null?b==null:a.equals(b)||a.equals(b.truncatedTo(java.time.temporal.ChronoUnit.MICROS));}
    private boolean processEvidenceAfterTransitionFailure(JdbcQrInterbankWorkRepository.LeasedWork item) {
        JsonNode evidence;
        try {
            evidence = network.evidence(item);
        } catch (QrInterbankNetworkClient.NetworkException evidenceError) {
            if (evidenceError.notFound) return false;
            throw evidenceError;
        }
        processEvidence(item, evidence);
        return true;
    }
    private void processEvidence(JdbcQrInterbankWorkRepository.LeasedWork item, JsonNode evidence) {
        if (evidence == null) {
            work.retry(item, "settlement evidence response is empty", false);
            return;
        }
        String state = evidence.path("state").asText("");
        if ("SETTLED_JOURNAL_COMMITTED".equals(state)) { settled(item, evidence); return; }
        if ("REJECTED_TERMINAL_EVIDENCE".equals(state)) { rejected(item, evidence); return; }
        work.retry(item, "unrecognized settlement evidence", true);
    }
    private boolean isContractFailure(QrInterbankNetworkClient.NetworkException e){ return e.getMessage()!=null && e.getMessage().matches("4(00|01|03|09|22).*network response"); }
    private void settled(JdbcQrInterbankWorkRepository.LeasedWork item, JsonNode e){
        validateEvidence(item, e, false);
        UUID central=uuid(e,"journal_id"); UUID reservationId=reservationId(item.transferId());
        var result=reservations.captureWorkerRecovery(participant,item.sourceParticipantId(),item.transferId(),item.sourceAccountId(),item.amountMinor(),item.currency(),item.protocolVersion(),item.paymentFingerprint(),item.idempotencyKey(),"SETTLED_JOURNAL_COMMITTED",central,central,e.path("evidence_hash").asText());
        network.captureEvidence(item,reservationId,result.journalId(),result.operationId(),e);
        work.complete(item,"CAPTURED",result.operationId(),result.journalId(),"SETTLED_JOURNAL_COMMITTED",central,central,e.path("evidence_hash").asText());
    }
    private void rejected(JdbcQrInterbankWorkRepository.LeasedWork item, JsonNode e){
        validateEvidence(item, e, true);
        UUID decision=uuid(e,"decision_id");
        var result=reservations.releaseWorkerRecovery(participant,item.sourceParticipantId(),item.transferId(),item.sourceAccountId(),item.amountMinor(),item.currency(),item.protocolVersion(),item.paymentFingerprint(),item.idempotencyKey(),"REJECTED_TERMINAL_EVIDENCE",decision,null,e.path("evidence_hash").asText());
        work.complete(item,"RELEASED",result.operationId(),null,"REJECTED_TERMINAL_EVIDENCE",decision,null,e.path("evidence_hash").asText());
    }
    private boolean identityMatches(JdbcQrInterbankWorkRepository.LeasedWork w,JsonNode e){return w.transferId().toString().equals(e.path("transfer_id").asText())&&w.sourceParticipantId().toString().equals(e.path("source_participant_id").asText())&&w.sourceAccountId().toString().equals(e.path("source_account_id").asText())&&w.destinationParticipantId().toString().equals(e.path("destination_participant_id").asText())&&w.destinationAccountId().toString().equals(e.path("destination_account_id").asText())&&w.amountMinor()==e.path("amount_minor").asLong(-1)&&w.currency().equals(e.path("currency").asText())&&w.paymentFingerprint().equals(e.path("payment_fingerprint").asText())&&w.correlationId().toString().equals(e.path("correlation_id").asText());}
    private void validateEvidence(JdbcQrInterbankWorkRepository.LeasedWork w, JsonNode e, boolean terminal){
        if (e == null || !JdbcQrReservationService.PROTOCOL_VERSION.equals(e.path("protocol_version").asText()) || !identityMatches(w,e)
                || !uuidNonzero(e,"clearing_account_id") || !sha256Field(e,"claim_digest") || !sha256Field(e,"instruction_request_hash")
                || !sha256Field(e,"evidence_hash") || !"USD".equals(e.path("currency").asText()) || e.path("amount_minor").asLong(-1) <= 0
                || !w.qrKind().equals(e.path("qr_kind").asText()) || !w.qrPayloadHash().equals(e.path("qr_payload_hash").asText())
                || !w.qrKeyId().toString().equals(e.path("qr_key_id").asText())
                || !java.util.Objects.equals(w.qrPayloadId()==null?null:w.qrPayloadId().toString(), e.path("qr_payload_id").isMissingNode()||e.path("qr_payload_id").isNull()?null:e.path("qr_payload_id").asText())
                || !java.util.Objects.equals(w.qrReference(), e.path("qr_reference").isMissingNode()?null:e.path("qr_reference").asText())
                || !java.util.Objects.equals(w.qrExpiresAt()==null?null:w.qrExpiresAt().toString(), e.path("qr_expires_at").isMissingNode()?null:parseInstant(e.path("qr_expires_at").asText()).toString())
                || !instructionRequestHashMatches(e) || !canonicalClaimDigest(w,e)
                || (!terminal && !"SETTLED_JOURNAL_COMMITTED".equals(e.path("state").asText()))
                || (terminal && (!"REJECTED_TERMINAL_EVIDENCE".equals(e.path("state").asText()) || !uuidNonzero(e,"decision_id") || !textPresent(e,"decision_source") || !textPresent(e,"authorization_reference") || (!e.path("journal_id").isMissingNode() && !e.path("journal_id").isNull())) )
                || (!terminal && !uuidNonzero(e,"journal_id")) || !canonicalEvidenceHash(e))
            throw new IllegalArgumentException("settlement evidence identity or hash mismatch");
    }
    private boolean sha256Field(JsonNode e,String field){ return textPresent(e,field) && e.path(field).asText().matches("[0-9a-f]{64}"); }
    private boolean uuidNonzero(JsonNode e,String field){ try { return !UUID.fromString(e.path(field).asText()).equals(new UUID(0,0)); } catch(Exception x){ return false; } }
    private boolean canonicalEvidenceHash(JsonNode e){
        try {
            ObjectNode n=mapper.createObjectNode();
            put(n,e,"protocol_version"); put(n,e,"transfer_id"); put(n,e,"state"); put(n,e,"source_participant_id"); put(n,e,"source_account_id"); put(n,e,"destination_participant_id"); put(n,e,"destination_account_id"); put(n,e,"clearing_account_id"); n.put("amount_minor",e.path("amount_minor").asLong()); put(n,e,"currency"); put(n,e,"payment_fingerprint"); put(n,e,"claim_digest"); put(n,e,"instruction_request_hash"); put(n,e,"correlation_id");
            if(textPresent(e,"request_hash")) put(n,e,"request_hash"); if(textPresent(e,"journal_id")) put(n,e,"journal_id"); if(textPresent(e,"decision_id")) put(n,e,"decision_id"); if(textPresent(e,"decision_source")) put(n,e,"decision_source"); if(textPresent(e,"authorization_reference")) put(n,e,"authorization_reference"); if(textPresent(e,"journal_created_at")) put(n,e,"journal_created_at"); put(n,e,"payer_capture"); if(textPresent(e,"qr_kind")) put(n,e,"qr_kind"); if(textPresent(e,"qr_payload_hash")) put(n,e,"qr_payload_hash"); if(textPresent(e,"qr_key_id")) put(n,e,"qr_key_id"); if(textPresent(e,"qr_payload_id")) put(n,e,"qr_payload_id"); if(textPresent(e,"qr_expires_at")) put(n,e,"qr_expires_at"); if(textPresent(e,"qr_reference")) put(n,e,"qr_reference");
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(goCompatibleEvidenceJson(n));
            return HexFormat.of().formatHex(digest).equals(e.path("evidence_hash").asText());
        } catch(Exception x){ return false; }
    }
    private byte[] goCompatibleEvidenceJson(JsonNode evidence) throws Exception {
        String json = mapper.writeValueAsString(evidence)
                .replace("&", "\\u0026")
                .replace("<", "\\u003c")
                .replace(">", "\\u003e")
                .replace(String.valueOf((char) 0x2028), "\\u2028")
                .replace(String.valueOf((char) 0x2029), "\\u2029");
        return json.getBytes(StandardCharsets.UTF_8);
    }
    private boolean instructionRequestHashMatches(JsonNode e){
        try { String value=String.join(":",e.path("source_participant_id").asText(),e.path("destination_participant_id").asText(),e.path("destination_account_id").asText(),e.path("clearing_account_id").asText(),Long.toString(e.path("amount_minor").asLong()),e.path("currency").asText()); return sha256(value).equals(e.path("instruction_request_hash").asText()) && (!textPresent(e,"request_hash") || e.path("request_hash").asText().equals(e.path("instruction_request_hash").asText())); } catch(Exception x){ return false; }
    }
    private boolean canonicalClaimDigest(JdbcQrInterbankWorkRepository.LeasedWork w, JsonNode e){
        try { String value=String.join("|",w.protocolVersion(),w.transferId().toString(),w.idempotencyKey(),w.sourceParticipantId().toString(),w.destinationParticipantId().toString(),w.sourceAccountId().toString(),w.destinationAccountId().toString(),e.path("clearing_account_id").asText(),Long.toString(w.amountMinor()),w.currency(),w.paymentFingerprint(),w.correlationId().toString(),w.qrKind(),w.qrPayloadHash(),w.qrPayloadId()==null?"":w.qrPayloadId().toString(),w.qrKeyId().toString(),(w.qrExpiresAt()==null?"":rfc3339Nano(w.qrExpiresAt()))+"|"+(w.qrReference()==null?"":w.qrReference())); return sha256(value).equals(e.path("claim_digest").asText()); } catch(Exception x){ return false; }
    }
    // Match Network's time.UTC().Format(time.RFC3339Nano) fractional-zero behavior.
    private String rfc3339Nano(Instant value){
        String text=value.toString();
        int fraction=text.indexOf('.');
        if(fraction<0) return text;
        int zone=text.indexOf('Z',fraction);
        if(zone<0) return text;
        int end=zone;
        while(end>fraction+1 && text.charAt(end-1)=='0') end--;
        return text.substring(0,end)+text.substring(zone);
    }
    private String sha256(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){return "";}}
    private void put(ObjectNode n,String field,Object value){ if(value instanceof UUID) n.put(field,value.toString()); else if(value instanceof Instant) n.put(field,value.toString()); else n.put(field,String.valueOf(value)); }
    private boolean textPresent(JsonNode e,String field){ return e.has(field) && !e.path(field).asText().isBlank(); }
    private void put(ObjectNode n,JsonNode e,String field){ n.put(field,e.path(field).asText()); }
    private UUID reservationId(UUID transfer){return jdbc.queryForObject("SELECT id FROM balance_reservation WHERE transfer_id=?",UUID.class,transfer);}
    private UUID uuid(JsonNode n,String field){try{return UUID.fromString(n.path(field).asText());}catch(Exception e){throw new IllegalArgumentException("invalid evidence "+field);}}
}
