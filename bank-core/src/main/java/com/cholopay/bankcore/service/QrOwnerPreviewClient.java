package com.cholopay.bankcore.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Read-only owner lookup using the same participant-bound URL/bearer map as owner claims. */
@Component
public class QrOwnerPreviewClient {
    private final ObjectMapper mapper;
    private final String routesJson;
    private final Duration timeout;
    private final boolean allowInsecureLocal;
    private final HttpClient http;

    public QrOwnerPreviewClient(ObjectMapper mapper, String routesJson, Duration timeout) {
        this(mapper, routesJson, timeout, false);
    }

    @Autowired
    public QrOwnerPreviewClient(ObjectMapper mapper,
            @Value("${cholopay.qr-owner.routes:}") String routesJson,
            @Value("${cholopay.qr-owner.http-timeout:2s}") Duration timeout,
            @Value("${cholopay.qr-owner.allow-insecure-local:false}") boolean allowInsecureLocal) {
        this.mapper=mapper; this.routesJson=routesJson==null?"":routesJson; this.timeout=timeout;
        this.allowInsecureLocal=allowInsecureLocal;
        this.http=HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    public CholoKeyService.Preview preview(UUID ownerId, UUID expectedKeyId, String payload) {
        try {
            JsonNode routes=mapper.readTree(routesJson);
            JsonNode route=routes==null?null:routes.get(ownerId.toString());
            if (route==null || !route.path("url").isTextual() || !route.path("token").isTextual()
                    || route.path("url").asText().isBlank() || route.path("token").asText().isBlank())
                throw new PreviewUnavailableException();
            String base=route.path("url").asText().replaceAll("/$", "");
            URI uri=URI.create(base+"/v1/qr/owner-previews");
            if (!uri.isAbsolute() || uri.getHost()==null || !"https".equalsIgnoreCase(uri.getScheme())
                    && !(allowInsecureLocal && "http".equalsIgnoreCase(uri.getScheme())))
                throw new PreviewUnavailableException();
            HttpRequest request=HttpRequest.newBuilder(uri).timeout(timeout)
                    .header("Authorization","Bearer "+route.path("token").asText())
                    .header("Content-Type","application/json").header("Accept","application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(new OwnerPreviewRequest(payload))))
                    .build();
            HttpResponse<String> response=http.send(request,HttpResponse.BodyHandlers.ofString());
            if (response.statusCode()==409) throw new OwnerQrRejectedException();
            if (response.statusCode()!=200) throw new PreviewUnavailableException();
            JsonNode body=mapper.readTree(response.body());
            UUID returnedOwner=uuid(body,"ownerParticipantId");
            UUID returnedKey=uuid(body,"qrKeyId");
            String expectedHash=sha256(payload);
            if (!ownerId.equals(returnedOwner) || !expectedKeyId.equals(returnedKey)
                    || !expectedHash.equals(text(body,"payloadHash"))) throw new PreviewUnavailableException();
            String owner=text(body,"owner"), recipient=text(body,"recipient"), kind=text(body,"kind");
            if (owner.isBlank() || recipient.isBlank() || !("STATIC".equals(kind)||"DYNAMIC".equals(kind))) throw new PreviewUnavailableException();
            Long amount=body.path("amountMinor").isIntegralNumber()?body.path("amountMinor").longValue():null;
            if ("DYNAMIC".equals(kind) && (amount==null || amount<=0)) throw new PreviewUnavailableException();
            String currency=text(body,"currency"), reference=nullableText(body,"reference");
            if (currency.isBlank()) throw new PreviewUnavailableException();
            return new CholoKeyService.Preview(returnedOwner,owner,returnedKey,expectedHash,recipient,kind,amount,currency,reference);
        } catch (OwnerQrRejectedException e) { throw e; }
          catch (PreviewUnavailableException e) { throw e; }
          catch (Exception e) { throw new PreviewUnavailableException(); }
    }
    private static UUID uuid(JsonNode n,String field) { try { return UUID.fromString(text(n,field)); } catch (RuntimeException e) { throw new PreviewUnavailableException(); } }
    private static String text(JsonNode n,String field) { if (n==null || !n.path(field).isTextual()) throw new PreviewUnavailableException(); return n.path(field).asText(); }
    private static String nullableText(JsonNode n,String field) { return n!=null && n.path(field).isTextual()?n.path(field).asText():null; }
    private static String sha256(String payload) { try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8))); } catch (Exception e) { throw new PreviewUnavailableException(); } }
    public record OwnerPreviewRequest(String payload) {}
    public static class PreviewUnavailableException extends RuntimeException {}
    public static class OwnerQrRejectedException extends RuntimeException {}
}
