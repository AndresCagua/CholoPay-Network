package com.cholopay.bankcore.outbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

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

    @Test void keepsLegacyStaticSecretWhenNoFileConfigured() {
        HttpOutboxClient client = new HttpOutboxClient("", "legacy-secret", "", Duration.ofSeconds(1));
        assertEquals(HttpOutboxClient.sign(1, "request", "body", "legacy-secret"), client.signatureForTest(1, "request", "body"));
    }
}
