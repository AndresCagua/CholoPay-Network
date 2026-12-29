package com.cholopay.bankcore.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Component
public class QrInterbankNetworkClient {
    private final ObjectMapper mapper; private final HttpClient http; private final String baseUrl, token; private final Duration timeout;
    public QrInterbankNetworkClient(ObjectMapper mapper, @Value("${cholopay.qr-network.base-url:}") String baseUrl,
                                    @Value("${cholopay.qr-network.participant-token:}") String token,
                                    @Value("${cholopay.qr-network.http-timeout:2s}") Duration timeout) {
        this.mapper=mapper; this.baseUrl=baseUrl==null?"":baseUrl.replaceAll("/$",""); this.token=token==null?"":token; this.timeout=timeout; this.http=HttpClient.newBuilder().connectTimeout(timeout).build();
    }
    public boolean configured(){ return !baseUrl.isBlank() && !token.isBlank(); }
    public void claim(JdbcQrInterbankWorkRepository.LeasedWork w) { Map<String,Object> b=new LinkedHashMap<>(); b.put("protocol_version",w.protocolVersion()); b.put("transfer_id",w.transferId()); b.put("idempotency_key",w.idempotencyKey()); b.put("source_participant_id",w.sourceParticipantId()); b.put("destination_participant_id",w.destinationParticipantId()); b.put("source_account_id",w.sourceAccountId()); b.put("destination_account_id",w.destinationAccountId()); b.put("amount_minor",w.amountMinor()); b.put("currency",w.currency()); b.put("payment_fingerprint",w.paymentFingerprint()); b.put("correlation_id",w.correlationId()); b.put("qr_kind",w.qrKind()); b.put("qr_payload_hash",w.qrPayloadHash()); b.put("qr_key_id",w.qrKeyId()); if (w.qrPayloadId()!=null) b.put("qr_payload_id",w.qrPayloadId()); if (w.qrExpiresAt()!=null) b.put("qr_expires_at",w.qrExpiresAt()); if (w.qrReference()!=null) b.put("qr_reference",w.qrReference()); post("/internal/v1/qr-instructions",b); }
    public void link(JdbcQrInterbankWorkRepository.LeasedWork w) { post("/internal/v1/qr-instruction-links", Map.of("transfer_id",w.transferId(),"source_participant_id",w.sourceParticipantId())); }
    public void validating(JdbcQrInterbankWorkRepository.LeasedWork w) { post("/internal/v1/qr-instructions/"+w.transferId()+"/validating", Map.of("causation_id",UUID.nameUUIDFromBytes(("qr-validating:"+w.transferId()).getBytes()))); }
    public void fundsReserved(JdbcQrInterbankWorkRepository.LeasedWork w) { post("/internal/v1/qr-instructions/"+w.transferId()+"/funds-reserved", Map.of("causation_id",UUID.nameUUIDFromBytes(("qr-funds-reserved:"+w.transferId()).getBytes()))); }
    public void ready(JdbcQrInterbankWorkRepository.LeasedWork w) { post("/internal/v1/qr-instructions/"+w.transferId()+"/ready-for-settlement", Map.of("causation_id",UUID.nameUUIDFromBytes(("qr-ready:"+w.transferId()).getBytes()))); }
    public void ownerRejected(UUID transferId, UUID ownerParticipantId, UUID decisionId, String authorizationReference) {
        Map<String,Object> body=new LinkedHashMap<>();
        body.put("transfer_id",transferId); body.put("owner_participant_id",ownerParticipantId);
        body.put("decision","REJECTED"); body.put("decision_id",decisionId); body.put("authorization_reference",authorizationReference);
        post("/internal/v1/qr-instruction-terminals/owner",body);
    }
    public JsonNode evidence(JdbcQrInterbankWorkRepository.LeasedWork w) { return request("GET","/internal/v1/settlements/"+w.transferId()+"/evidence",null); }
    public void captureEvidence(JdbcQrInterbankWorkRepository.LeasedWork w, UUID reservationId, UUID bankJournalId, UUID captureId, JsonNode e) {
        Map<String,Object> b=new LinkedHashMap<>(); b.put("transfer_id",w.transferId()); b.put("protocol_version",w.protocolVersion()); b.put("source_participant_id",w.sourceParticipantId()); b.put("source_account_id",w.sourceAccountId()); b.put("destination_participant_id",w.destinationParticipantId()); b.put("destination_account_id",w.destinationAccountId()); b.put("clearing_account_id",UUID.fromString(e.path("clearing_account_id").asText())); b.put("amount_minor",w.amountMinor()); b.put("currency",w.currency()); b.put("payment_fingerprint",w.paymentFingerprint()); b.put("claim_digest",e.path("claim_digest").asText()); b.put("instruction_request_hash",e.path("instruction_request_hash").asText()); b.put("correlation_id",w.correlationId()); b.put("reservation_id",reservationId); b.put("payer_bank_journal_id",bankJournalId); b.put("capture_id",captureId); post("/internal/v1/settlements/"+w.transferId()+"/capture-evidence",b);
    }
    private void post(String path,Object body){ request("POST",path,body); }
    private JsonNode request(String method,String path,Object body){
        if(!configured()) throw new NetworkException(false,"network is not configured");
        try { String json=body==null?null:mapper.writeValueAsString(body); HttpRequest.Builder b=HttpRequest.newBuilder(URI.create(baseUrl+path)).timeout(timeout).header("Authorization","Bearer "+token).header("Accept","application/json"); if(body!=null)b.header("Content-Type","application/json"); HttpRequest r=b.method(method,json==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json)).build(); HttpResponse<String> response=http.send(r,HttpResponse.BodyHandlers.ofString()); if(response.statusCode()>=200&&response.statusCode()<300) return response.body().isBlank()?mapper.createObjectNode():mapper.readTree(response.body()); throw new NetworkException(response.statusCode()==404,response.statusCode()+" network response"); } catch(NetworkException e){throw e;} catch(Exception e){throw new NetworkException(false,e.getMessage());}
    }
    public static final class NetworkException extends RuntimeException { final boolean notFound; NetworkException(boolean n,String m){super(m);notFound=n;} }
}
