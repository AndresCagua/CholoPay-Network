package com.cholopay.bankcore.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Reads the host-managed key ring on every operation; the file is never modified here. */
public final class AdapterHmacKeyRing {
    private static final int MAX_FILE_BYTES = 16 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path file;

    public AdapterHmacKeyRing(Path file) {
        if (file == null) throw new IllegalArgumentException("key file is required");
        this.file = file;
    }

    public String active() { return read().active(); }

    public List<String> verificationKeys() {
        KeySet keys = read();
        List<String> result = new ArrayList<>(2);
        result.add(keys.active());
        if (keys.previous() != null) result.add(keys.previous());
        return List.copyOf(result);
    }

    private KeySet read() {
        byte[] bytes;
        try (var input = Files.newInputStream(file)) {
            bytes = input.readNBytes(MAX_FILE_BYTES + 1);
        } catch (IOException e) {
            throw new KeyFileReadException("unable to read HMAC key file", e);
        }
        try {
            if (bytes.length > MAX_FILE_BYTES) throw new IllegalStateException("HMAC key file exceeds size limit");
            JsonNode root;
            try (var parser = JSON.createParser(bytes)) {
                root = JSON.readTree(parser);
                if (parser.nextToken() != null) throw new IllegalStateException("invalid HMAC key file");
            }
            if (root == null || !root.isObject()) throw new IllegalStateException("invalid HMAC key file");
            var fields = root.fieldNames();
            while (fields.hasNext()) {
                String field = fields.next();
                if (!field.equals("active") && !field.equals("previous")) throw new IllegalStateException("invalid HMAC key file");
            }
            JsonNode activeNode = root.get("active"), previousNode = root.get("previous");
            if (activeNode == null || !activeNode.isTextual() || activeNode.textValue().isBlank()) throw new IllegalStateException("invalid HMAC key file");
            if (previousNode != null && (!previousNode.isTextual() || previousNode.textValue().isBlank())) throw new IllegalStateException("invalid HMAC key file");
            return new KeySet(activeNode.textValue(), previousNode == null ? null : previousNode.textValue());
        } catch (IOException | RuntimeException e) {
            if (e instanceof IllegalStateException state) throw state;
            throw new IllegalStateException("invalid HMAC key file", e);
        }
    }

    public static final class KeyFileReadException extends IllegalStateException {
        public KeyFileReadException(String message, IOException cause) { super(message, cause); }
    }

    private record KeySet(String active, String previous) {}
}
