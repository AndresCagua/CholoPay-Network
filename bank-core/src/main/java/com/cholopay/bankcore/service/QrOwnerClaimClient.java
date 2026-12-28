package com.cholopay.bankcore.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Calls the QR owner's bank using a separately configured participant-bound route and bearer. */
@Component
public class QrOwnerClaimClient {
    private final ObjectMapper mapper; private final String routesJson; private final Duration timeout; private final HttpClient http;
    public QrOwnerClaimClient(ObjectMapper mapper, @Value("${cholopay.qr-owner.routes:}") String routesJson,
                              @Value("${cholopay.qr-owner.http-timeout:2s}") Duration timeout) {
        this.mapper=mapper; this.routesJson=routesJson==null?"":routesJson; this.timeout=timeout;
        this.http=HttpClient.newBuilder().connectTimeout(timeout).build();
    }
    public JsonNode claim(JdbcQrInterbankWorkRepository.LeasedWork w) {
        try {
            JsonNode routes=mapper.readTree(routesJson);
            JsonNode route=routes==null?null:routes.get(w.destinationParticipantId().toString());
            if(route==null || !route.path("url").isTextual() || !route.path("token").isTextual()
                    || route.path("url").asText().isBlank() || route.path("token").asText().isBlank())
                throw new OwnerClaimException("owner QR route is not configured", false);
            String url=route.path("url").asText().replaceAll("/$","")+"/internal/v1/qr/owner-claims";
            Map<String,Object> body=new LinkedHashMap<>();
            body.put("transfer_id",w.transferId()); body.put("idempotency_key",w.idempotencyKey());
            body.put("destination_participant_id",w.destinationParticipantId()); body.put("destination_account_id",w.destinationAccountId()); body.put("qr_key_id",w.qrKeyId());
            body.put("amount_minor",w.amountMinor()); body.put("currency",w.currency()); body.put("qr_kind",w.qrKind());
            body.put("qr_payload_hash",w.qrPayloadHash()); if(w.qrPayloadId()!=null) body.put("qr_payload_id",w.qrPayloadId());
            if(w.qrExpiresAt()!=null) body.put("qr_expires_at",w.qrExpiresAt()); if(w.qrReference()!=null) body.put("qr_reference",w.qrReference());
            HttpRequest request=HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                    .header("Authorization","Bearer "+route.path("token").asText()).header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build();
            HttpResponse<String> response=http.send(request,HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()>=200&&response.statusCode()<300) return mapper.readTree(response.body());
            throw new OwnerClaimException(response.statusCode()+" owner claim response",response.statusCode()==404);
        } catch(OwnerClaimException e){throw e;} catch(Exception e){throw new OwnerClaimException(e.getMessage(),false);}
    }
    public static final class OwnerClaimException extends RuntimeException { final boolean notFound; OwnerClaimException(String message, boolean notFound){super(message);this.notFound=notFound;} }
}
