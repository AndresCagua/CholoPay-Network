package com.cholopay.bankcore.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AdapterHmacKeyRingTest {
    @TempDir Path directory;

    @Test void reloadsAtomicRotationsAndRetiresPrevious() throws IOException {
        Path file = directory.resolve("keys.json");
        write(file, "{\"active\":\"old-test-key\"}");
        AdapterHmacKeyRing ring = new AdapterHmacKeyRing(file);
        assertEquals("old-test-key", ring.active());
        write(file, "{\"active\":\"new-test-key\",\"previous\":\"old-test-key\"}");
        assertEquals("new-test-key", ring.active());
        assertTrue(ring.verificationKeys().contains("old-test-key"));
        write(file, "{\"active\":\"new-test-key\"}");
        assertFalse(ring.verificationKeys().contains("old-test-key"));
    }

    @Test void rejectsMalformedUnreadableAndUnconfiguredFilesWithoutFallback() throws IOException {
        Path file = directory.resolve("keys.json");
        AdapterHmacKeyRing ring = new AdapterHmacKeyRing(file);
        assertThrows(IllegalStateException.class, ring::active);
        write(file, "{\"active\":\"\"}");
        assertThrows(IllegalStateException.class, ring::active);
        write(file, "{\"previous\":\"old\"}");
        assertThrows(IllegalStateException.class, ring::active);
        write(file, "not-json");
        assertThrows(IllegalStateException.class, ring::active);
        write(file, "{\"active\":\"ok\"} trailing");
        assertThrows(IllegalStateException.class, ring::active);
        write(file, " ".repeat(16 * 1024 + 1));
        assertThrows(IllegalStateException.class, ring::active);
    }

    private static void write(Path path, String value) throws IOException { Files.writeString(path, value); }
}
