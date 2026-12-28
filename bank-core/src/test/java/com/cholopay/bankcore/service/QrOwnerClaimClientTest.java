package com.cholopay.bankcore.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QrOwnerClaimClientTest {
    @Test
    void postsOwnerClaimToTheBankControllerRouteWithOwnerBearer() throws Exception {
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/qr/owner-claims", exchange -> {
            path.set(exchange.getRequestURI().getPath());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] response = "{\"accepted\":true}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(202, response.length);
            try (var output = exchange.getResponseBody()) {
                output.write(response);
            }
        });
        server.start();
        try {
            UUID destinationParticipant = UUID.randomUUID();
            UUID transfer = UUID.randomUUID();
            UUID event = UUID.randomUUID();
            var work = new JdbcQrInterbankWorkRepository.LeasedWork(
                    transfer, event, "owner-claim-idem", UUID.randomUUID(), UUID.randomUUID(),
                    destinationParticipant, UUID.randomUUID(), 250, "USD", "p22-qr-v1", "a".repeat(64),
                    UUID.randomUUID(), "qr-reference", "PENDING", 1, null, null, "STATIC", "b".repeat(64),
                    UUID.randomUUID(), null, null, null, UUID.randomUUID());
            String routes = new ObjectMapper().writeValueAsString(Map.of(destinationParticipant.toString(), Map.of(
                    "url", "http://127.0.0.1:" + server.getAddress().getPort(), "token", "owner-secret")));
            var client = new QrOwnerClaimClient(new ObjectMapper(), routes, Duration.ofSeconds(2));

            var response = client.claim(work);

            assertEquals("/v1/qr/owner-claims", path.get());
            assertEquals("Bearer owner-secret", authorization.get());
            assertEquals(true, response.path("accepted").asBoolean());
        } finally {
            server.stop(0);
        }
    }
}
