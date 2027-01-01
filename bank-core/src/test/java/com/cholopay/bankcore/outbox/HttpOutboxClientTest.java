package com.cholopay.bankcore.outbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class HttpOutboxClientTest {
    @TempDir Path directory;

    @Test void fileModeSignsWithReloadedActiveKeyAndRejectsBrokenFileWithoutStaticFallback() throws Exception {
        Path file = directory.resolve("keys.json");
        Files.writeString(file, "{\"active\":\"synthetic-old\"}");
        HttpOutboxClient client = new HttpOutboxClient("", "legacy-secret", file.toString(), Duration.ofSeconds(1));
        assertEquals(HttpOutboxClient.sign(1, "request", "body", "synthetic-old"), client.signatureForTest(1, "request", "body"));
        Files.writeString(file, "{\"active\":\"synthetic-new\",\"previous\":\"synthetic-old\"}");
        assertEquals(HttpOutboxClient.sign(1, "request", "body", "synthetic-new"), client.signatureForTest(1, "request", "body"));
        Files.writeString(file, "{}");
        assertThrows(IllegalStateException.class, () -> client.signatureForTest(1, "request", "body"));
    }

    @Test void localKeyFileReadFailureIsRetryableAndCanRecover() throws Exception {
        Path file = directory.resolve("keys.json");
        AtomicInteger deliveries = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/deliver", exchange -> {
            deliveries.incrementAndGet();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        try {
            HttpOutboxClient client = new HttpOutboxClient("http://127.0.0.1:" + server.getAddress().getPort() + "/deliver",
                    "legacy-secret", file.toString(), Duration.ofSeconds(2));
            assertEquals(OutboxClient.DeliveryResult.AMBIGUOUS_FAILURE, client.send("{}"));
            assertEquals(0, deliveries.get());

            Files.writeString(file, "{\"active\":\"recovered-key\"}");
            assertEquals(OutboxClient.DeliveryResult.SUCCESS, client.send("{}"));
            assertEquals(1, deliveries.get());
        } finally {
            server.stop(0);
        }
    }

    @Test void malformedKeyFileFailsClosedWithoutSending() throws Exception {
        Path file = directory.resolve("malformed.json");
        Files.writeString(file, "{not-json");
        AtomicInteger deliveries = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/deliver", exchange -> {
            deliveries.incrementAndGet();
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        try {
            HttpOutboxClient client = new HttpOutboxClient("http://127.0.0.1:" + server.getAddress().getPort() + "/deliver",
                    "legacy-secret", file.toString(), Duration.ofSeconds(2));
            assertEquals(OutboxClient.DeliveryResult.AUTH_FAILURE, client.send("{}"));
            assertEquals(0, deliveries.get());
        } finally {
            server.stop(0);
        }
    }

    @Test void keepsLegacyStaticSecretWhenNoFileConfigured() {
        HttpOutboxClient client = new HttpOutboxClient("", "legacy-secret", "", Duration.ofSeconds(1));
        assertEquals(HttpOutboxClient.sign(1, "request", "body", "legacy-secret"), client.signatureForTest(1, "request", "body"));
    }
}
