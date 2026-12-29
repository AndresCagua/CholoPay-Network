package com.cholopay.bankcore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("acceptance")
@EnabledIfEnvironmentVariable(named = "QR_E2E_ENABLED", matches = "true")
class QrInterbankCrossBankAcceptanceTest {
    private static final String COSTA = "http://bank-core:8080";
    private static final String SIERRA = "http://bank-core-sierra:8080";
    private static final String NETWORK = "http://network:8080";
    private static final long AMOUNT = 250;
    private static final UUID COSTA_QR_CLEARING_ACCOUNT_ID =
            UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final UUID SIERRA_QR_CLEARING_ACCOUNT_ID =
            UUID.fromString("00000000-0000-0000-0000-000000000014");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    @Test
    void remoteDynamicQrSettlesCapturesAndDeliversExactlyOnce() throws Exception {
        String bankToken = requiredEnv("BANK_API_TOKEN", "bank-local-test-only");
        String sierraBankToken = requiredEnv("SIERRA_BANK_API_TOKEN", "bank-sierra-local-test-only");
        String qrParticipantToken = requiredEnv("QR_NETWORK_PARTICIPANT_TOKEN", "costa-qr-participant-local-only");

        JsonNode receiver = createCustomer(SIERRA, sierraBankToken, "qr-e2e-sierra-" + UUID.randomUUID());
        String receiverToken = receiver.path("access_token").asText();
        UUID receiverAccount = UUID.fromString(receiver.path("accounts").get(0).path("account_id").asText());
        String keyValue = "qr-e2e-" + UUID.randomUUID();
        JsonNode key = expect(request("POST", SIERRA + "/v1/keys", receiverToken, "qr-e2e-key-" + UUID.randomUUID(),
                        Map.of("accountId", receiverAccount.toString(), "keyType", "RANDOM", "keyValue", keyValue,
                                "accountKind", "PERSONAL")),
                201, "create Sierra owner key");
        UUID keyId = UUID.fromString(key.path("keyId").asText());
        String reference = "qr-e2e-" + UUID.randomUUID();
        JsonNode dynamicQr = expect(request("POST", SIERRA + "/v1/keys/" + keyId + "/qr/dynamic", receiverToken, null,
                        Map.of("amountMinor", AMOUNT, "reference", reference,
                                "expiresAt", Instant.now().plusSeconds(1800).toString())),
                201, "create Sierra dynamic QR");
        String payload = dynamicQr.path("payload").asText();
        assertTrue(!payload.isBlank(), "Sierra must return a dynamic QR payload");

        JsonNode payer = createCustomer(COSTA, bankToken, "qr-e2e-costa-" + UUID.randomUUID());
        String payerToken = payer.path("access_token").asText();
        UUID payerAccount = UUID.fromString(payer.path("accounts").get(0).path("account_id").asText());
        fundCostaPayer(payerAccount);
        provisionCostaQrClearingAccount();
        fundSierraQrClearingAccount();

        String idempotencyKey = "qr-e2e-payment-" + UUID.randomUUID();
        Map<String, Object> payment = Map.of("source_account_id", payerAccount.toString(), "payload", payload);
        HttpResponse<String> firstResponse = request("POST", COSTA + "/v1/qr/payments", payerToken, idempotencyKey, payment);
        assertTrue(firstResponse.statusCode() == 200 || firstResponse.statusCode() == 202,
                "Costa payment must be accepted: " + firstResponse.body());
        JsonNode first = parse(firstResponse, "Costa QR payment");
        UUID transferId = UUID.fromString(first.path("transfer_id").asText());

        HttpResponse<String> replayResponse = request("POST", COSTA + "/v1/qr/payments", payerToken, idempotencyKey, payment);
        assertTrue(replayResponse.statusCode() == 200 || replayResponse.statusCode() == 202,
                "identical replay must remain accepted: " + replayResponse.body());
        JsonNode replay = parse(replayResponse, "Costa QR payment replay");
        assertEquals(transferId.toString(), replay.path("transfer_id").asText(), "replay must preserve transfer identity");

        String lastObserved = "no reservation status yet";
        boolean completed = false;
        Instant deadline = Instant.now().plusSeconds(60);
        while (Instant.now().isBefore(deadline)) {
            HttpResponse<String> reservationResponse = request("GET",
                    COSTA + "/v1/qr/reservations/" + transferId, payerToken, null, null);
            HttpResponse<String> payerBalanceResponse = request("GET",
                    COSTA + "/v1/accounts/" + payerAccount + "/balance", payerToken, null, null);
            HttpResponse<String> receiverBalanceResponse = request("GET",
                    SIERRA + "/v1/accounts/" + receiverAccount + "/balance", receiverToken, null, null);
            if (reservationResponse.statusCode() == 200 && payerBalanceResponse.statusCode() == 200
                    && receiverBalanceResponse.statusCode() == 200) {
                JsonNode reservation = parse(reservationResponse, "Costa reservation status");
                JsonNode payerBalance = parse(payerBalanceResponse, "Costa payer balance");
                JsonNode receiverBalance = parse(receiverBalanceResponse, "Sierra receiver balance");
                lastObserved = "reservation=" + reservation.path("status").asText()
                        + ", Costa available=" + payerBalance.path("available_balance_minor").asText()
                        + ", Sierra available=" + receiverBalance.path("available_balance_minor").asText();
                if ("CAPTURED".equals(reservation.path("status").asText())
                        && payerBalance.path("balance_minor").asLong(-1) == 1000 - AMOUNT
                        && payerBalance.path("available_balance_minor").asLong(-1) == 1000 - AMOUNT
                        && receiverBalance.path("balance_minor").asLong(-1) == AMOUNT
                        && receiverBalance.path("available_balance_minor").asLong(-1) == AMOUNT) {
                    completed = true;
                    break;
                }
            }
            Thread.sleep(250);
        }
        assertTrue(completed, "cross-bank QR did not reach captured and delivered state: " + lastObserved);

        HttpResponse<String> evidenceResponse = request("GET",
                NETWORK + "/internal/v1/settlements/" + transferId + "/evidence", qrParticipantToken, null, null);
        JsonNode evidence = expect(evidenceResponse, 200, "network settlement evidence");
        assertEquals("SETTLED_JOURNAL_COMMITTED", evidence.path("state").asText());
        assertTrue(evidence.path("evidence_hash").asText().matches("[0-9a-f]{64}"),
                "settlement evidence must carry its durable hash");

        HttpResponse<String> consumedQr = request("POST", SIERRA + "/v1/qr/verify", null, null,
                Map.of("payload", payload));
        assertEquals(409, consumedQr.statusCode(), "the owner bank must consume its dynamic QR exactly once");

        HttpResponse<String> finalReplayResponse = request("POST", COSTA + "/v1/qr/payments", payerToken, idempotencyKey, payment);
        assertTrue(finalReplayResponse.statusCode() == 200 || finalReplayResponse.statusCode() == 202,
                "post-settlement replay must remain accepted: " + finalReplayResponse.body());
        JsonNode finalReplay = parse(finalReplayResponse, "settled QR replay");
        assertEquals(transferId.toString(), finalReplay.path("transfer_id").asText());
        Thread.sleep(500);
        assertEquals(1000 - AMOUNT, balance(COSTA, payerAccount, payerToken, "balance_minor"),
                "replay must not debit Costa twice");
        assertEquals(AMOUNT, balance(SIERRA, receiverAccount, receiverToken, "balance_minor"),
                "replay must not credit Sierra twice");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "P23_QR_EXPIRY_E2E", matches = "true")
    void expiredRemoteDynamicQrReleasesOnlyAfterOwnerExpiryEvidence() throws Exception {
        long pollDelayMillis = Long.parseLong(requiredEnv("P23_QR_EXPIRY_POLL_DELAY_MS", "1000"));
        String bankToken = requiredEnv("BANK_API_TOKEN", "bank-local-test-only");
        String sierraBankToken = requiredEnv("SIERRA_BANK_API_TOKEN", "bank-sierra-local-test-only");
        String qrParticipantToken = requiredEnv("QR_NETWORK_PARTICIPANT_TOKEN", "costa-qr-participant-local-only");

        JsonNode receiver = createCustomer(SIERRA, sierraBankToken, "qr-expiry-sierra-" + UUID.randomUUID());
        String receiverToken = receiver.path("access_token").asText();
        UUID receiverAccount = UUID.fromString(receiver.path("accounts").get(0).path("account_id").asText());
        String keyValue = "qr-expiry-" + UUID.randomUUID();
        JsonNode key = expect(request("POST", SIERRA + "/v1/keys", receiverToken, "qr-expiry-key-" + UUID.randomUUID(),
                        Map.of("accountId", receiverAccount.toString(), "keyType", "RANDOM", "keyValue", keyValue,
                                "accountKind", "PERSONAL")),
                201, "create Sierra owner key");
        UUID keyId = UUID.fromString(key.path("keyId").asText());

        JsonNode payer = createCustomer(COSTA, bankToken, "qr-expiry-costa-" + UUID.randomUUID());
        String payerToken = payer.path("access_token").asText();
        UUID payerAccount = UUID.fromString(payer.path("accounts").get(0).path("account_id").asText());
        fundCostaPayer(payerAccount);
        provisionCostaQrClearingAccount();
        fundSierraQrClearingAccount();

        // A successful transfer establishes a completed recovery-scheduler cycle before the expiry case.
        String warmupReference = "qr-expiry-warmup-" + UUID.randomUUID();
        Instant warmupExpiry = Instant.now().plusSeconds(1800);
        JsonNode warmupQr = expect(request("POST", SIERRA + "/v1/keys/" + keyId + "/qr/dynamic", receiverToken, null,
                        Map.of("amountMinor", AMOUNT, "reference", warmupReference, "expiresAt", warmupExpiry.toString())),
                201, "create warmup QR");
        String warmupPayload = warmupQr.path("payload").asText();
        String warmupIdempotencyKey = "qr-expiry-warmup-payment-" + UUID.randomUUID();
        Map<String, Object> warmupPayment = Map.of("source_account_id", payerAccount.toString(), "payload", warmupPayload);
        HttpResponse<String> warmupResponse = request("POST", COSTA + "/v1/qr/payments", payerToken,
                warmupIdempotencyKey, warmupPayment);
        assertTrue(warmupResponse.statusCode() == 200 || warmupResponse.statusCode() == 202,
                "warmup payment must be accepted: " + warmupResponse.body());
        UUID warmupTransferId = UUID.fromString(parse(warmupResponse, "warmup QR payment").path("transfer_id").asText());
        // Allow one durable recovery retry in addition to the next fixed-delay poll.
        JsonNode warmupReservation = awaitReservationStatus(warmupTransferId, payerToken,
                2 * pollDelayMillis + 30_000, Set.of("CAPTURED"));
        assertEquals("CAPTURED", warmupReservation.path("status").asText());
        JsonNode warmupEvidence = expect(request("GET", NETWORK + "/internal/v1/settlements/" + warmupTransferId
                        + "/evidence", qrParticipantToken, null, null),
                200, "warmup settlement evidence");
        assertEquals("SETTLED_JOURNAL_COMMITTED", warmupEvidence.path("state").asText());
        assertEquals(750, balance(COSTA, payerAccount, payerToken, "balance_minor"));
        Instant deliveryDeadline = Instant.now().plusSeconds(30);
        while (Instant.now().isBefore(deliveryDeadline)
                && balance(SIERRA, receiverAccount, receiverToken, "balance_minor") != AMOUNT) Thread.sleep(250);
        assertEquals(AMOUNT, balance(SIERRA, receiverAccount, receiverToken, "balance_minor"),
                "warmup settlement must finish receiver delivery before the expiry case");
        Thread.sleep(250);

        String reference = "qr-expiry-target-" + UUID.randomUUID();
        Instant expiresAt = Instant.now().plusSeconds(45).truncatedTo(ChronoUnit.MICROS);
        JsonNode expiringQr = expect(request("POST", SIERRA + "/v1/keys/" + keyId + "/qr/dynamic", receiverToken, null,
                        Map.of("amountMinor", AMOUNT, "reference", reference, "expiresAt", expiresAt.toString())),
                201, "create expiring Sierra dynamic QR");
        String payload = expiringQr.path("payload").asText();
        String idempotencyKey = "qr-expiry-payment-" + UUID.randomUUID();
        Map<String, Object> payment = Map.of("source_account_id", payerAccount.toString(), "payload", payload);
        HttpResponse<String> firstResponse = request("POST", COSTA + "/v1/qr/payments", payerToken, idempotencyKey, payment);
        assertEquals(202, firstResponse.statusCode(), "expired-later remote QR must first reserve as pending: " + firstResponse.body());
        JsonNode first = parse(firstResponse, "expiring QR payment");
        UUID transferId = UUID.fromString(first.path("transfer_id").asText());
        assertEquals("PENDING", first.path("state").asText());

        JsonNode reservation = expect(request("GET", COSTA + "/v1/qr/reservations/" + transferId, payerToken, null, null),
                200, "active reservation before owner expiry");
        assertEquals("ACTIVE", reservation.path("status").asText());
        assertEquals(500, balance(COSTA, payerAccount, payerToken, "available_balance_minor"));
        HttpResponse<String> ownerQrCheck = request("POST", SIERRA + "/v1/qr/verify", null, null, Map.of("payload", payload));
        assertEquals(200, ownerQrCheck.statusCode(), "Costa reservation must not consume the owner QR");

        while (Instant.now().isBefore(expiresAt)) Thread.sleep(100);
        JsonNode terminal = awaitReservationStatus(transferId, payerToken, 2 * pollDelayMillis + 30_000,
                Set.of("RELEASED", "CAPTURED"));
        assertEquals("RELEASED", terminal.path("status").asText(),
                "owner expiry must release the reservation rather than capture it");
        assertTrue(terminal.path("journal_id").isMissingNode() || terminal.path("journal_id").isNull(),
                "owner expiry release must not create a capture journal");
        assertEquals(750, balance(COSTA, payerAccount, payerToken, "balance_minor"),
                "release must leave Costa's posted balance unchanged after the warmup transfer");
        assertEquals(750, balance(COSTA, payerAccount, payerToken, "available_balance_minor"),
                "release must restore Costa's available balance");
        assertEquals(250, balance(SIERRA, receiverAccount, receiverToken, "balance_minor"),
                "owner expiry must not credit Sierra");

        JsonNode terminalEvidence = expect(request("GET", NETWORK + "/internal/v1/settlements/" + transferId
                        + "/evidence", qrParticipantToken, null, null),
                200, "owner expiry terminal evidence");
        assertEquals("REJECTED_TERMINAL_EVIDENCE", terminalEvidence.path("state").asText());
        assertEquals("QR_OWNER_EXPIRY", terminalEvidence.path("decision_source").asText());
        assertTrue(!terminalEvidence.path("decision_id").asText().isBlank());
        assertTrue(terminalEvidence.path("authorization_reference").asText().startsWith("qr-owner-expired:"));
        assertTrue(terminalEvidence.path("evidence_hash").asText().matches("[0-9a-f]{64}"));
        assertTrue(terminalEvidence.path("journal_id").isMissingNode() || terminalEvidence.path("journal_id").isNull(),
                "terminal owner expiry evidence must not contain a central journal");

        HttpResponse<String> replayResponse = request("POST", COSTA + "/v1/qr/payments", payerToken, idempotencyKey, payment);
        assertTrue(replayResponse.statusCode() == 200 || replayResponse.statusCode() == 202,
                "post-release replay must remain accepted: " + replayResponse.body());
        JsonNode replay = parse(replayResponse, "released QR replay");
        assertEquals(transferId.toString(), replay.path("transfer_id").asText());
        assertEquals("REJECTED", replay.path("state").asText());
        assertEquals(750, balance(COSTA, payerAccount, payerToken, "balance_minor"));
        assertEquals(250, balance(SIERRA, receiverAccount, receiverToken, "balance_minor"));
    }

    private static JsonNode awaitReservationStatus(UUID transferId, String payerToken, long timeoutMillis,
                                                    Set<String> terminalStatuses) throws Exception {
        Instant deadline = Instant.now().plusMillis(timeoutMillis);
        String observed = "no reservation response";
        while (Instant.now().isBefore(deadline)) {
            HttpResponse<String> response = request("GET", COSTA + "/v1/qr/reservations/" + transferId,
                    payerToken, null, null);
            if (response.statusCode() == 200) {
                JsonNode value = parse(response, "QR reservation polling");
                observed = value.path("status").asText("missing status");
                if (terminalStatuses.contains(observed)) return value;
            } else {
                observed = "HTTP " + response.statusCode() + ": " + response.body();
            }
            Thread.sleep(250);
        }
        throw new AssertionError("QR reservation did not reach " + terminalStatuses + "; last observed: " + observed);
    }

    private static JsonNode createCustomer(String bank, String bankToken, String reference) throws Exception {
        return expect(request("POST", bank + "/v1/customers", bankToken, null,
                        Map.of("synthetic_reference", reference)),
                201, "create synthetic customer");
    }

    private static long balance(String bank, UUID account, String customerToken, String field) throws Exception {
        JsonNode response = expect(request("GET", bank + "/v1/accounts/" + account + "/balance", customerToken, null, null),
                200, "read account balance");
        return response.path(field).asLong(-1);
    }

    private static void fundCostaPayer(UUID accountId) throws Exception {
        String databaseUrl = requiredEnv("DB_URL", "jdbc:postgresql://costa-db:5432/cholopay_costa");
        String user = requiredEnv("DB_USER", "cholopay");
        String password = requiredEnv("DB_PASSWORD", "cholopay_local_only");
        try (var connection = DriverManager.getConnection(databaseUrl, user, password);
             var statement = connection.prepareStatement("UPDATE ledger_account SET posted_balance_minor=1000, reserved_balance_minor=0 WHERE id=? AND participant_id='BANCO_COSTA'")) {
            statement.setObject(1, accountId);
            assertEquals(1, statement.executeUpdate(), "isolated Costa payer account must be seeded");
        }
    }

    private static void provisionCostaQrClearingAccount() throws Exception {
        String databaseUrl = requiredEnv("DB_URL", "jdbc:postgresql://costa-db:5432/cholopay_costa");
        String user = requiredEnv("DB_USER", "cholopay");
        String password = requiredEnv("DB_PASSWORD", "cholopay_local_only");
        String sql = "INSERT INTO ledger_account(id,owner_ref,currency,posted_balance_minor,reserved_balance_minor,participant_id) "
                + "VALUES (?,'synthetic-qr-interbank-clearing-costa','USD',0,0,'BANCO_COSTA') "
                + "ON CONFLICT (id) DO UPDATE SET posted_balance_minor=EXCLUDED.posted_balance_minor, "
                + "reserved_balance_minor=EXCLUDED.reserved_balance_minor "
                + "WHERE ledger_account.participant_id='BANCO_COSTA' "
                + "AND ledger_account.owner_ref='synthetic-qr-interbank-clearing-costa' "
                + "AND ledger_account.currency='USD' AND ledger_account.customer_id IS NULL";
        try (var connection = DriverManager.getConnection(databaseUrl, user, password);
             var statement = connection.prepareStatement(sql)) {
            statement.setObject(1, COSTA_QR_CLEARING_ACCOUNT_ID);
            assertEquals(1, statement.executeUpdate(), "isolated Costa QR clearing account must be provisioned");
        }
    }

    private static void fundSierraQrClearingAccount() throws Exception {
        String databaseUrl = requiredEnv("SIERRA_DB_URL", "jdbc:postgresql://sierra-db:5432/cholopay_sierra");
        String user = requiredEnv("DB_USER", "cholopay");
        String password = requiredEnv("DB_PASSWORD", "cholopay_local_only");
        String sql = "INSERT INTO ledger_account(id,owner_ref,currency,posted_balance_minor,reserved_balance_minor,participant_id) "
                + "VALUES (?,'synthetic-qr-interbank-clearing-sierra','USD',1000,0,'BANCO_SIERRA') "
                + "ON CONFLICT (id) DO UPDATE SET posted_balance_minor=EXCLUDED.posted_balance_minor, "
                + "reserved_balance_minor=EXCLUDED.reserved_balance_minor "
                + "WHERE ledger_account.participant_id='BANCO_SIERRA' "
                + "AND ledger_account.owner_ref='synthetic-qr-interbank-clearing-sierra' "
                + "AND ledger_account.currency='USD' AND ledger_account.customer_id IS NULL";
        try (var connection = DriverManager.getConnection(databaseUrl, user, password);
             var statement = connection.prepareStatement(sql)) {
            statement.setObject(1, SIERRA_QR_CLEARING_ACCOUNT_ID);
            assertEquals(1, statement.executeUpdate(), "isolated Sierra QR clearing account must be provisioned and funded");
        }
    }

    private static HttpResponse<String> request(String method, String url, String bearer, String idempotencyKey,
                                                Object body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8))
                .header("Accept", "application/json");
        if (bearer != null) builder.header("Authorization", "Bearer " + bearer);
        if (idempotencyKey != null) builder.header("Idempotency-Key", idempotencyKey);
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body), StandardCharsets.UTF_8));
        }
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static JsonNode expect(HttpResponse<String> response, int expectedStatus, String operation) throws Exception {
        assertEquals(expectedStatus, response.statusCode(), operation + " response: " + response.body());
        return parse(response, operation);
    }

    private static JsonNode parse(HttpResponse<String> response, String operation) throws Exception {
        try {
            return JSON.readTree(response.body());
        } catch (Exception invalidJson) {
            throw new AssertionError(operation + " returned invalid JSON: " + response.body(), invalidJson);
        }
    }

    private static String requiredEnv(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
