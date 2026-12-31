package com.cholopay.bankcore.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class QrOwnerPreviewClientTest {
    private final ObjectMapper mapper=new ObjectMapper();

    @Test void refusesPlainHttpOwnerRouteWithoutExplicitSandboxOptIn() throws Exception {
        UUID owner=UUID.randomUUID(), key=UUID.randomUUID(); AtomicInteger calls=new AtomicInteger();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/qr/owner-previews", exchange->{ calls.incrementAndGet(); exchange.sendResponseHeaders(200,-1); exchange.close(); });
        server.start();
        try {
            String routes="{\""+owner+"\":{\"url\":\"http://127.0.0.1:"+server.getAddress().getPort()+"\",\"token\":\"owner-secret\"}}";
            assertNotNull(mapper.readTree(routes), "fixture must parse before testing HTTP rejection");
            var client=new QrOwnerPreviewClient(mapper,routes,Duration.ofSeconds(2),false);
            assertThrows(QrOwnerPreviewClient.PreviewUnavailableException.class,()->client.preview(owner,key,"payload"));
            assertEquals(0,calls.get());
        } finally { server.stop(0); }
    }

    @Test void returnsOnlyOwnerResponseBoundToExpectedParticipantKeyAndPayload() throws Exception {
        UUID owner=UUID.randomUUID(), key=UUID.randomUUID(); String payload="cholokey.qr.v1.test";
        String digest=sha(payload); AtomicInteger calls=new AtomicInteger();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/qr/owner-previews", exchange->{
            calls.incrementAndGet();
            assertEquals("POST",exchange.getRequestMethod());
            assertEquals("Bearer owner-secret",exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] response=mapper.writeValueAsBytes(Map.of("ownerParticipantId",owner.toString(),"qrKeyId",key.toString(),"payloadHash",digest,
                    "owner","bank-remote","recipient","••••1234","kind","DYNAMIC","amountMinor",725,"currency","USD","reference","invoice"));
            exchange.sendResponseHeaders(200,response.length);
            try(var out=exchange.getResponseBody()){out.write(response);}
        }); server.start();
        try {
            var client=client(owner,server,"/v1/qr/owner-previews");
            var result=client.preview(owner,key,payload);
            assertEquals(1,calls.get()); assertEquals(owner,result.ownerParticipantId()); assertEquals(key,result.qrKeyId());
            assertEquals(digest,result.payloadHash()); assertEquals("••••1234",result.recipientKey()); assertEquals("DYNAMIC",result.kind());
            assertEquals(725,result.amountMinor()); assertEquals("USD",result.currency());
        } finally { server.stop(0); }
    }

    @Test void rejectsMalformedOrMismatchedOwnerResponsesAsUnavailable() throws Exception {
        UUID owner=UUID.randomUUID(), key=UUID.randomUUID(); String payload="payload", digest=sha(payload);
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/qr/owner-previews", exchange->{
            byte[] response=mapper.writeValueAsBytes(Map.of("ownerParticipantId",UUID.randomUUID().toString(),"qrKeyId",key.toString(),
                    "payloadHash",digest,"owner","wrong","recipient","••••1234","kind","STATIC","currency","USD"));
            exchange.sendResponseHeaders(200,response.length); try(var out=exchange.getResponseBody()){out.write(response);}
        }); server.start();
        try { assertThrows(QrOwnerPreviewClient.PreviewUnavailableException.class,()->client(owner,server,"/v1/qr/owner-previews").preview(owner,key,payload)); }
        finally { server.stop(0); }
    }

    @Test void rejectsOwnerResponseWithoutVerifiableCurrency() throws Exception {
        UUID owner = UUID.randomUUID(), key = UUID.randomUUID();
        String payload = "payload", digest = sha(payload);
        var currency = new java.util.concurrent.atomic.AtomicReference<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/qr/owner-previews", exchange -> {
            var response = mapper.createObjectNode().put("ownerParticipantId", owner.toString())
                    .put("qrKeyId", key.toString()).put("payloadHash", digest).put("owner", "bank-remote")
                    .put("recipient", "••••1234").put("kind", "DYNAMIC").put("amountMinor", 725);
            if (currency.get() != null) response.put("currency", currency.get());
            byte[] body = mapper.writeValueAsBytes(response);
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        server.start();
        try {
            var client = client(owner, server, "/v1/qr/owner-previews");
            assertThrows(QrOwnerPreviewClient.PreviewUnavailableException.class,
                    () -> client.preview(owner, key, payload));
            currency.set(" ");
            assertThrows(QrOwnerPreviewClient.PreviewUnavailableException.class,
                    () -> client.preview(owner, key, payload));
        } finally { server.stop(0); }
    }

    @Test void doesNotFollowRedirectsAndKeepsOwnerRejectionDistinct() throws Exception {
        UUID owner=UUID.randomUUID(), key=UUID.randomUUID(); AtomicInteger redirected=new AtomicInteger();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/qr/owner-previews", exchange->{ exchange.getResponseHeaders().add("Location","/private"); exchange.sendResponseHeaders(302,-1); exchange.close(); });
        server.createContext("/private", exchange->{redirected.incrementAndGet();exchange.sendResponseHeaders(200,-1);exchange.close();}); server.start();
        try { assertThrows(QrOwnerPreviewClient.PreviewUnavailableException.class,()->client(owner,server,"/v1/qr/owner-previews").preview(owner,key,"payload")); assertEquals(0,redirected.get()); }
        finally { server.stop(0); }
        HttpServer rejected=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        rejected.createContext("/v1/qr/owner-previews", exchange->{exchange.sendResponseHeaders(409,-1);exchange.close();}); rejected.start();
        try { assertThrows(QrOwnerPreviewClient.OwnerQrRejectedException.class,()->client(owner,rejected,"/v1/qr/owner-previews").preview(owner,key,"payload")); }
        finally { rejected.stop(0); }
    }

    private QrOwnerPreviewClient client(UUID owner,HttpServer server,String ignoredPath) {
        String routes="{\""+owner+"\":{\"url\":\"http://127.0.0.1:"+server.getAddress().getPort()+"\",\"token\":\"owner-secret\"}}";
        return new QrOwnerPreviewClient(mapper,routes,Duration.ofSeconds(2),true);
    }
    private static String sha(String payload) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8))); }
}
