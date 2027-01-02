package com.cholopay.bankcore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("acceptance")
@EnabledIfEnvironmentVariable(named = "QR_E2E_ENABLED", matches = "true")
class QrInterbankCrossBankAcceptanceTest {
    private static final String COSTA = "http://bank-core:8080";
    private static final String SIERRA = "http://bank-core-sierra:8080";
    private static final String ORIENTE = "http://bank-core-oriente:8080";
    private static final String NETWORK = "http://network:8080";
    private static final long AMOUNT = 250;
    private static final UUID COSTA_QR_CLEARING_ACCOUNT_ID =
            UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    @ParameterizedTest
    @ValueSource(strings = {"SIERRA", "ORIENTE"})
    void remoteStaticQrSettlesCapturesAndDeliversExactlyOnce(String destinationBank) throws Exception {
        String bankToken = requiredEnv("BANK_API_TOKEN", "bank-local-test-only");
        String receiverBank;
        String receiverBankToken;
        UUID receiverClearingAccount;
        String receiverDatabaseUrl;
        if ("SIERRA".equals(destinationBank)) {
            receiverBank = SIERRA;
            receiverBankToken = requiredEnv("SIERRA_BANK_API_TOKEN", "bank-sierra-local-test-only");
            receiverClearingAccount = UUID.fromString("00000000-0000-0000-0000-000000000014");
            receiverDatabaseUrl = requiredEnv("SIERRA_DB_URL", "jdbc:postgresql://sierra-db:5432/cholopay_sierra");
        } else if ("ORIENTE".equals(destinationBank)) {
            receiverBank = ORIENTE;
            receiverBankToken = requiredEnv("ORIENTE_BANK_API_TOKEN", "bank-oriente-local-test-only");
            receiverClearingAccount = UUID.fromString("00000000-0000-0000-0000-000000000024");
            receiverDatabaseUrl = requiredEnv("ORIENTE_DB_URL", "jdbc:postgresql://oriente-db:5432/cholopay_oriente");
        } else {
            throw new IllegalArgumentException("unsupported destination bank: " + destinationBank);
        }
        String qrParticipantToken = requiredEnv("QR_NETWORK_PARTICIPANT_TOKEN", "costa-qr-participant-local-only");

        JsonNode receiver = createCustomer(receiverBank, receiverBankToken,
                "qr-e2e-" + destinationBank + "-" + UUID.randomUUID());
        String receiverToken = receiver.path("access_token").asText();
        UUID receiverAccount = UUID.fromString(receiver.path("accounts").get(0).path("account_id").asText());
        String keyValue = "qr-e2e-" + UUID.randomUUID();
        JsonNode key = expect(request("POST", receiverBank + "/v1/keys", receiverToken, "qr-e2e-key-" + UUID.randomUUID(),
                        Map.of("accountId", receiverAccount.toString(), "keyType", "RANDOM", "keyValue", keyValue,
                                "accountKind", "PERSONAL")),
                201, "create " + destinationBank + " owner key");
        UUID keyId = UUID.fromString(key.path("keyId").asText());
        JsonNode staticQr = expect(request("GET", receiverBank + "/v1/keys/" + keyId + "/qr", receiverToken, null, null),
                200, "create remote static QR");
        String payload = staticQr.path("payload").asText();
        assertTrue(!payload.isBlank(), destinationBank + " must return a static QR payload");

        JsonNode payer = createCustomer(COSTA, bankToken, "qr-e2e-costa-" + UUID.randomUUID());
        String payerToken = payer.path("access_token").asText();
        UUID payerAccount = UUID.fromString(payer.path("accounts").get(0).path("account_id").asText());
        fundCostaPayer(payerAccount);
        requireCostaQrClearingAccount();
        requireQrClearingAccount(receiverDatabaseUrl, receiverClearingAccount,
                "synthetic-qr-interbank-clearing-" + destinationBank.toLowerCase(), "BANCO_" + destinationBank);

        String idempotencyKey = "qr-e2e-payment-" + UUID.randomUUID();
        Map<String, Object> payment = Map.of("source_account_id", payerAccount.toString(), "payload", payload,
                "amount_minor", AMOUNT);
        var ready = new CyclicBarrier(2);
        Callable<JsonNode> submit = () -> {
            ready.await(5, TimeUnit.SECONDS);
            HttpResponse<String> response = request("POST", COSTA + "/v1/qr/payments", payerToken,
                    idempotencyKey, payment);
            assertTrue(response.statusCode() == 200 || response.statusCode() == 202,
                    "concurrent identical submission must be accepted: " + response.body());
            return parse(response, "concurrent Costa QR payment");
        };
        UUID transferId;
        var executor = Executors.newFixedThreadPool(2);
        try {
            var firstAttempt = executor.submit(submit);
            var secondAttempt = executor.submit(submit);
            transferId = UUID.fromString(firstAttempt.get(15, TimeUnit.SECONDS).path("transfer_id").asText());
            JsonNode replay = secondAttempt.get(15, TimeUnit.SECONDS);
            assertEquals(transferId.toString(), replay.path("transfer_id").asText(),
                    "concurrent replay must preserve transfer identity");
        } finally {
            executor.shutdownNow();
        }

        String lastObserved = "no reservation status yet";
        boolean completed = false;
        Instant deadline = Instant.now().plusSeconds(60);
        while (Instant.now().isBefore(deadline)) {
            HttpResponse<String> reservationResponse = request("GET",
                    COSTA + "/v1/qr/reservations/" + transferId, payerToken, null, null);
            HttpResponse<String> payerBalanceResponse = request("GET",
                    COSTA + "/v1/accounts/" + payerAccount + "/balance", payerToken, null, null);
            HttpResponse<String> receiverBalanceResponse = request("GET",
                    receiverBank + "/v1/accounts/" + receiverAccount + "/balance", receiverToken, null, null);
            if (reservationResponse.statusCode() == 200 && payerBalanceResponse.statusCode() == 200
                    && receiverBalanceResponse.statusCode() == 200) {
                JsonNode reservation = parse(reservationResponse, "Costa reservation status");
                JsonNode payerBalance = parse(payerBalanceResponse, "Costa payer balance");
                JsonNode receiverBalance = parse(receiverBalanceResponse, destinationBank + " receiver balance");
                lastObserved = "reservation=" + reservation.path("status").asText()
                        + ", Costa available=" + payerBalance.path("available_balance_minor").asText()
                        + ", " + destinationBank + " available=" + receiverBalance.path("available_balance_minor").asText();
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
        assertTrue(completed, "cross-bank QR to " + destinationBank + " did not reach captured and delivered state: " + lastObserved);

        HttpResponse<String> evidenceResponse = request("GET",
                NETWORK + "/internal/v1/settlements/" + transferId + "/evidence", qrParticipantToken, null, null);
        JsonNode evidence = expect(evidenceResponse, 200, "network settlement evidence");
        assertEquals("SETTLED_JOURNAL_COMMITTED", evidence.path("state").asText());
        assertTrue(evidence.path("evidence_hash").asText().matches("[0-9a-f]{64}"),
                "settlement evidence must carry its durable hash");

        HttpResponse<String> reusableQr = request("POST", receiverBank + "/v1/qr/verify", null, null,
                Map.of("payload", payload));
        JsonNode verifiedStaticQr = expect(reusableQr, 200, "verify reusable remote static QR");
        assertTrue(verifiedStaticQr.path("accepted").asBoolean(), "a static QR remains reusable after payment");

        var conflict = expect(request("POST", COSTA + "/v1/qr/payments", payerToken, idempotencyKey,
                        Map.of("source_account_id", payerAccount.toString(), "payload", payload, "amount_minor", AMOUNT + 1)),
                409, "reject changed amount on the settled payment key");
        assertEquals("idempotency_conflict", conflict.path("code").asText());
        JsonNode unrelated = createCustomer(receiverBank, receiverBankToken, "qr-e2e-control-" + UUID.randomUUID());
        String unrelatedToken = unrelated.path("access_token").asText();
        UUID unrelatedAccount = UUID.fromString(unrelated.path("accounts").get(0).path("account_id").asText());
        String unrelatedKey = expect(request("POST", receiverBank + "/v1/keys", unrelatedToken,
                        "qr-e2e-control-key-" + UUID.randomUUID(), Map.of("accountId", unrelatedAccount.toString(),
                                "keyType", "RANDOM", "keyValue", "qr-e2e-" + UUID.randomUUID(), "accountKind", "PERSONAL")),
                201, "create unrelated owner key").path("keyId").asText();
        String unrelatedPayload = expect(request("GET", receiverBank + "/v1/keys/" + unrelatedKey + "/qr",
                unrelatedToken, null, null), 200, "create unrelated static QR").path("payload").asText();
        assertTrue(!unrelatedPayload.isBlank(), "control account must have a valid static QR payload");
        var recipientConflict = expect(request("POST", COSTA + "/v1/qr/payments", payerToken, idempotencyKey,
                        Map.of("source_account_id", payerAccount.toString(), "payload", unrelatedPayload, "amount_minor", AMOUNT)),
                409, "reject changed recipient on the settled payment key");
        assertEquals("idempotency_conflict", recipientConflict.path("code").asText());

        HttpResponse<String> finalReplayResponse = request("POST", COSTA + "/v1/qr/payments", payerToken, idempotencyKey, payment);
        assertTrue(finalReplayResponse.statusCode() == 200 || finalReplayResponse.statusCode() == 202,
                "post-settlement replay must remain accepted: " + finalReplayResponse.body());
        JsonNode finalReplay = parse(finalReplayResponse, "settled QR replay");
        assertEquals(transferId.toString(), finalReplay.path("transfer_id").asText());
        Thread.sleep(500);
        assertEquals(1000 - AMOUNT, balance(COSTA, payerAccount, payerToken, "balance_minor"),
                "replay must not debit Costa twice");
        assertEquals(AMOUNT, balance(receiverBank, receiverAccount, receiverToken, "balance_minor"),
                "replay must not credit " + destinationBank + " twice");
        assertEquals(0, balance(receiverBank, unrelatedAccount, unrelatedToken, "balance_minor"),
                "rejecting a changed recipient must not credit the unrelated account");
    }

    @Test
    void concurrentDistinctPaymentsCannotBothSpendOneBalance() throws Exception {
        long competingAmount = 700;
        JsonNode payer = createCustomer(COSTA, requiredEnv("BANK_API_TOKEN", "bank-local-test-only"),
                "qr-contention-payer-" + UUID.randomUUID());
        String payerToken = payer.path("access_token").asText();
        UUID payerAccount = UUID.fromString(payer.path("accounts").get(0).path("account_id").asText());
        fundCostaPayer(payerAccount);
        requireCostaQrClearingAccount();
        requireSierraQrClearingAccount();
        PaymentTarget first = createContentionTarget();
        PaymentTarget second = createContentionTarget();

        var ready = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        HttpResponse<String> firstResponse;
        HttpResponse<String> secondResponse;
        try {
            var firstAttempt = executor.submit(() -> submitCompetingPayment(ready, payerToken, payerAccount, first, competingAmount));
            var secondAttempt = executor.submit(() -> submitCompetingPayment(ready, payerToken, payerAccount, second, competingAmount));
            firstResponse = firstAttempt.get(15, TimeUnit.SECONDS);
            secondResponse = secondAttempt.get(15, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
        boolean firstWon = firstResponse.statusCode() == 200 || firstResponse.statusCode() == 202;
        var success = firstWon ? firstResponse : secondResponse;
        var rejected = firstWon ? secondResponse : firstResponse;
        assertTrue(success.statusCode() == 200 || success.statusCode() == 202,
                "one payment must be accepted: " + success.statusCode());
        JsonNode error = expect(rejected, 422, "reject second debit for insufficient funds");
        assertEquals("insufficient_funds", error.path("code").asText());
        assertTrue(!error.hasNonNull("transfer_id"), "the rejected payment must not return a transfer");

        UUID transferId = UUID.fromString(parse(success, "accepted competing payment").path("transfer_id").asText());
        var reservation = awaitReservationStatus(transferId, payerToken, 30_000, Set.of("CAPTURED", "RELEASED"));
        assertEquals("CAPTURED", reservation.path("status").asText());
        assertEquals(competingAmount, reservation.path("amount_minor").asLong(-1));
        assertEquals("USD", reservation.path("currency").asText());
        long remaining = 1000 - competingAmount;
        long payerPosted = balance(COSTA, payerAccount, payerToken, "balance_minor");
        assertEquals(remaining, payerPosted);
        assertEquals(payerPosted, balance(COSTA, payerAccount, payerToken, "available_balance_minor"));

        var winner = firstWon ? first : second;
        var loser = firstWon ? second : first;
        Instant deadline = Instant.now().plusSeconds(30);
        long credited = balance(SIERRA, winner.account(), winner.token(), "balance_minor");
        while (credited != competingAmount && Instant.now().isBefore(deadline)) {
            Thread.sleep(250);
            credited = balance(SIERRA, winner.account(), winner.token(), "balance_minor");
        }
        assertEquals(competingAmount, credited);
        long rejectedCredit = balance(SIERRA, loser.account(), loser.token(), "balance_minor");
        assertEquals(0, rejectedCredit);
        assertEquals(1000, payerPosted + credited + rejectedCredit, "posted balances must conserve the payer's starting funds");
        assertPaymentReadsAreScoped(transferId, payerToken);
        JsonNode payerMovements = movements(COSTA, payerAccount, payerToken);
        assertEquals(2, payerMovements.size(), "only funding and the accepted debit are posted");
        assertMovement(payerMovements.get(0), payerAccount, competingAmount, "DEBIT");
        assertMovement(payerMovements.get(1), payerAccount, 1000, "CREDIT");
        JsonNode winnerMovements = movements(SIERRA, winner.account(), winner.token());
        assertEquals(1, winnerMovements.size(), "exactly one receiver entry is posted");
        assertMovement(winnerMovements.get(0), winner.account(), competingAmount, "CREDIT");
        assertEquals(0, movements(SIERRA, loser.account(), loser.token()).size(), "no entry for the rejected payment");
    }

    private static JsonNode movements(String bank, UUID account, String token) throws Exception {
        var page = expect(request("GET", bank + "/v1/accounts/" + account + "/movements", token, null, null),
                200, "read posted movements");
        assertTrue(page.path("data").isArray());
        assertTrue(!page.hasNonNull("next_cursor"), "all fixture movements must fit in one page");
        return page.path("data");
    }

    private static void assertMovement(JsonNode entry, UUID account, long amount, String direction) {
        assertEquals(account.toString(), entry.path("account_id").asText());
        assertEquals(amount, entry.path("amount_minor").asLong(-1));
        assertEquals(direction, entry.path("direction").asText());
        assertEquals("USD", entry.path("currency").asText());
        UUID.fromString(entry.path("journal_id").asText());
    }

    private static void assertPaymentReadsAreScoped(UUID transfer, String ownerToken) throws Exception {
        JsonNode other = createCustomer(COSTA, requiredEnv("BANK_API_TOKEN", "bank-local-test-only"),
                "qr-unrelated-customer-" + UUID.randomUUID());
        String reservationUrl = COSTA + "/v1/qr/reservations/" + transfer;
        var notFound = expect(request("GET", reservationUrl, other.path("access_token").asText(), null, null),
                404, "deny reservation read by another Costa customer");
        assertEquals("account_not_found", notFound.path("title").asText());
        assertEquals(404, notFound.path("status").asInt());
        assertEquals("the customer source account was not found", notFound.path("detail").asText());
        assertEquals("account_not_found", notFound.path("code").asText());
        assertEquals("CAPTURED", expect(request("GET", reservationUrl, ownerToken, null, null), 200,
                "allow the payer to read the captured reservation").path("status").asText());

        String evidenceUrl = NETWORK + "/internal/v1/settlements/" + transfer + "/evidence";
        var rejected = request("GET", evidenceUrl, requiredEnv("ORIENTE_QR_NETWORK_PARTICIPANT_TOKEN",
                "oriente-qr-participant-local-only"), null, null);
        assertEquals(404, rejected.statusCode(), "deny evidence read by an unrelated participant");
        assertEquals("evidencia no encontrada\n", rejected.body());
        String costa = requiredEnv("QR_NETWORK_PARTICIPANT_TOKEN", "costa-qr-participant-local-only");
        assertEquals("SETTLED_JOURNAL_COMMITTED", expect(request("GET", evidenceUrl, costa, null, null),
                200, "allow a participant to read its settlement evidence").path("state").asText());
    }

    private record PaymentTarget(UUID account, String token, String payload, String paymentKey) {}

    private static PaymentTarget createContentionTarget() throws Exception {
        JsonNode customer = createCustomer(SIERRA, requiredEnv("SIERRA_BANK_API_TOKEN", "bank-sierra-local-test-only"),
                "qr-contention-recipient-" + UUID.randomUUID());
        String token = customer.path("access_token").asText();
        UUID account = UUID.fromString(customer.path("accounts").get(0).path("account_id").asText());
        String key = expect(request("POST", SIERRA + "/v1/keys", token, "qr-key-" + UUID.randomUUID(),
                Map.of("accountId", account.toString(), "keyType", "RANDOM", "keyValue", "qr-" + UUID.randomUUID(),
                        "accountKind", "PERSONAL")), 201, "create contention recipient key").path("keyId").asText();
        String payload = expect(request("GET", SIERRA + "/v1/keys/" + key + "/qr", token, null, null),
                200, "create contention recipient QR").path("payload").asText();
        assertTrue(!payload.isBlank());
        return new PaymentTarget(account, token, payload, "qr-contention-" + UUID.randomUUID());
    }

    private static HttpResponse<String> submitCompetingPayment(CyclicBarrier ready, String token, UUID payer,
                                                                PaymentTarget target, long amount) throws Exception {
        ready.await(5, TimeUnit.SECONDS);
        return request("POST", COSTA + "/v1/qr/payments", token, target.paymentKey(),
                Map.of("source_account_id", payer.toString(), "payload", target.payload(), "amount_minor", amount));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "P25_QR_RESTART_E2E", matches = "true")
    void restartBeforeCentralConfirmationKeepsReservationUntilSettlementCanResume() throws Exception {
        Path phase = Path.of("/phase");
        JsonNode payer = createCustomer(COSTA, requiredEnv("BANK_API_TOKEN", "bank-local-test-only"),
                "qr-before-settlement-payer-" + UUID.randomUUID());
        String token = payer.path("access_token").asText();
        UUID account = UUID.fromString(payer.path("accounts").get(0).path("account_id").asText());
        fundCostaPayer(account);
        requireCostaQrClearingAccount();
        requireSierraQrClearingAccount();
        PaymentTarget target = createContentionTarget();
        Map<String, Object> payment = Map.of("source_account_id", account.toString(), "payload", target.payload(),
                "amount_minor", AMOUNT);

        Path pause = phase.resolve("pause-ready");
        Files.createFile(pause);
        UUID transfer;
        String participantToken = requiredEnv("QR_NETWORK_PARTICIPANT_TOKEN", "costa-qr-participant-local-only");
        try {
            JsonNode pending = expect(request("POST", COSTA + "/v1/qr/payments", token, target.paymentKey(), payment),
                    202, "accept reservation without central confirmation");
            transfer = UUID.fromString(pending.path("transfer_id").asText());
            awaitPhase(phase.resolve("ready-blocked"), 30);
            assertEquals(transfer.toString(), Files.readString(phase.resolve("ready-blocked")).strip());
            assertPendingWithoutCentralConfirmation(transfer, account, token, target, participantToken);
            Files.writeString(phase.resolve("pre-restart-required"), transfer.toString());
            awaitPhase(phase.resolve("pre-restarted"), 75);
            assertPendingWithoutCentralConfirmation(transfer, account, token, target, participantToken);
        } finally {
            Files.delete(pause);
        }

        var replay = request("POST", COSTA + "/v1/qr/payments", token, target.paymentKey(), payment);
        assertTrue(replay.statusCode() == 200 || replay.statusCode() == 202, "the pending payment must replay after restart");
        assertEquals(transfer.toString(), parse(replay, "pending payment replay").path("transfer_id").asText());
        assertEquals("CAPTURED", awaitReservationStatus(transfer, token, 45_000, Set.of("CAPTURED", "RELEASED"))
                .path("status").asText());
        var confirmed = expect(request("GET", NETWORK + "/internal/v1/settlements/" + transfer + "/evidence",
                participantToken, null, null), 200, "confirm recovered settlement");
        assertEquals("SETTLED_JOURNAL_COMMITTED", confirmed.path("state").asText());
        assertSingleDeliveryAfterRestart(account, token, target);
    }

    private static void assertPendingWithoutCentralConfirmation(UUID transfer, UUID account, String token,
                                                                PaymentTarget target, String participantToken) throws Exception {
        JsonNode reservation = expect(request("GET", COSTA + "/v1/qr/reservations/" + transfer, token, null, null),
                200, "read pending reservation");
        assertEquals("ACTIVE", reservation.path("status").asText());
        assertEquals(1000, balance(COSTA, account, token, "balance_minor"));
        assertEquals(1000 - AMOUNT, balance(COSTA, account, token, "available_balance_minor"));
        assertEquals(0, balance(SIERRA, target.account(), target.token(), "balance_minor"));
        var evidence = request("GET", NETWORK + "/internal/v1/settlements/" + transfer + "/evidence", participantToken, null, null);
        assertEquals(404, evidence.statusCode(), "central settlement evidence must not exist while readiness is paused");
    }

    private static void awaitPhase(Path marker, long timeoutSeconds) throws Exception {
        Instant deadline = Instant.now().plusSeconds(timeoutSeconds);
        while (!Files.exists(marker) && Instant.now().isBefore(deadline)) Thread.sleep(200);
        assertTrue(Files.exists(marker), "expected isolated fixture marker " + marker.getFileName());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "P25_QR_RESTART_E2E", matches = "true")
    void lostResponseAfterAcceptanceReplaysCommittedPaymentAfterProcessRestart() throws Exception {
        Path phase = Path.of("/phase");
        JsonNode payer = createCustomer(COSTA, requiredEnv("BANK_API_TOKEN", "bank-local-test-only"),
                "qr-restart-payer-" + UUID.randomUUID());
        String payerToken = payer.path("access_token").asText();
        UUID payerAccount = UUID.fromString(payer.path("accounts").get(0).path("account_id").asText());
        fundCostaPayer(payerAccount);
        requireCostaQrClearingAccount();
        requireSierraQrClearingAccount();
        PaymentTarget target = createContentionTarget();
        Map<String, Object> payment = Map.of("source_account_id", payerAccount.toString(), "payload", target.payload(),
                "amount_minor", AMOUNT);

        var lost = request("POST", "http://qr-lost-response:8080/v1/qr/payments", payerToken,
                target.paymentKey(), payment);
        assertEquals(504, lost.statusCode(), "the client must not receive the original bank receipt");
        UUID transfer = UUID.fromString(Files.readString(phase.resolve("response-hidden")).strip());
        String participantToken = requiredEnv("QR_NETWORK_PARTICIPANT_TOKEN", "costa-qr-participant-local-only");
        String evidenceUrl = NETWORK + "/internal/v1/settlements/" + transfer + "/evidence";
        assertEquals("CAPTURED", awaitReservationStatus(transfer, payerToken, 30_000, Set.of("CAPTURED", "RELEASED"))
                .path("status").asText());
        JsonNode committed = expect(request("GET", evidenceUrl, participantToken, null, null), 200, "read central evidence");
        assertEquals("SETTLED_JOURNAL_COMMITTED", committed.path("state").asText());
        String evidenceHash = committed.path("evidence_hash").asText();
        assertTrue(evidenceHash.matches("[0-9a-f]{64}"), "central evidence must have a durable identity");
        Files.writeString(phase.resolve("restart-required"), transfer.toString());
        awaitPhase(phase.resolve("restarted"), 75);

        var replay = request("POST", COSTA + "/v1/qr/payments", payerToken, target.paymentKey(), payment);
        assertTrue(replay.statusCode() == 200 || replay.statusCode() == 202, "replay must be accepted");
        assertEquals(transfer.toString(), parse(replay, "payment replay after restart").path("transfer_id").asText());
        JsonNode recovered = expect(request("GET", evidenceUrl, participantToken, null, null), 200, "read restarted central evidence");
        assertEquals("SETTLED_JOURNAL_COMMITTED", recovered.path("state").asText());
        assertEquals(evidenceHash, recovered.path("evidence_hash").asText());
        assertSingleDeliveryAfterRestart(payerAccount, payerToken, target);
    }

    private static void assertSingleDeliveryAfterRestart(UUID payerAccount, String payerToken, PaymentTarget target)
            throws Exception {
        Instant deliveryDeadline = Instant.now().plusSeconds(30);
        long received = balance(SIERRA, target.account(), target.token(), "balance_minor");
        while (received != AMOUNT && Instant.now().isBefore(deliveryDeadline)) {
            Thread.sleep(250);
            received = balance(SIERRA, target.account(), target.token(), "balance_minor");
        }
        assertEquals(AMOUNT, received, "the receiver must get exactly one credit despite the lost response");
        assertEquals(1000 - AMOUNT, balance(COSTA, payerAccount, payerToken, "balance_minor"));
        assertEquals(1000 - AMOUNT, balance(COSTA, payerAccount, payerToken, "available_balance_minor"));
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
        requireCostaQrClearingAccount();
        requireSierraQrClearingAccount();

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
        UUID poolAccountId = UUID.fromString("00000000-0000-4000-8000-000000000025");
        UUID transferId = UUID.randomUUID();
        UUID journalId = UUID.randomUUID();
        try (var connection = DriverManager.getConnection(databaseUrl, user, password)) {
            connection.setAutoCommit(false);
            try {
                try (var statement = connection.prepareStatement("UPDATE ledger_account SET posted_balance_minor=posted_balance_minor-1000 "
                        + "WHERE id=? AND participant_id='BANCO_COSTA' AND owner_ref='system:sandbox-funding-pool' "
                        + "AND currency='USD' AND customer_id IS NULL AND posted_balance_minor-reserved_balance_minor>=1000")) {
                    statement.setObject(1, poolAccountId);
                    assertEquals(1, statement.executeUpdate(), "Costa sandbox funding pool must cover the acceptance fixture");
                }
                try (var statement = connection.prepareStatement("UPDATE ledger_account SET posted_balance_minor=posted_balance_minor+1000 "
                        + "WHERE id=? AND participant_id='BANCO_COSTA' AND currency='USD' AND customer_id IS NOT NULL AND reserved_balance_minor=0")) {
                    statement.setObject(1, accountId);
                    assertEquals(1, statement.executeUpdate(), "isolated Costa payer account must be funded");
                }
                try (var statement = connection.prepareStatement("INSERT INTO journal(id,transaction_id,idempotency_key,correlation_id) VALUES (?,?,?,?)")) {
                    statement.setObject(1, journalId);
                    statement.setObject(2, transferId);
                    statement.setString(3, "qr-e2e-funding:" + transferId);
                    statement.setObject(4, UUID.randomUUID());
                    statement.executeUpdate();
                }
                try (var statement = connection.prepareStatement("INSERT INTO journal_entry(id,journal_id,account_id,amount_minor,direction,currency) "
                        + "VALUES (?,?,?,1000,'DEBIT','USD'), (?,?,?,1000,'CREDIT','USD')")) {
                    statement.setObject(1, UUID.randomUUID());
                    statement.setObject(2, journalId);
                    statement.setObject(3, poolAccountId);
                    statement.setObject(4, UUID.randomUUID());
                    statement.setObject(5, journalId);
                    statement.setObject(6, accountId);
                    statement.executeUpdate();
                }
                connection.commit();
            } catch (Exception failure) {
                connection.rollback();
                throw failure;
            }
        }
    }

    private static void requireCostaQrClearingAccount() throws Exception {
        String databaseUrl = requiredEnv("DB_URL", "jdbc:postgresql://costa-db:5432/cholopay_costa");
        requireQrClearingAccount(databaseUrl, COSTA_QR_CLEARING_ACCOUNT_ID,
                "synthetic-qr-interbank-clearing-costa", "BANCO_COSTA");
    }

    private static void requireQrClearingAccount(String databaseUrl, UUID clearingAccountId,
                                                  String ownerRef, String participant) throws Exception {
        String user = requiredEnv("DB_USER", "cholopay");
        String password = requiredEnv("DB_PASSWORD", "cholopay_local_only");
        String sql = "SELECT COUNT(*) FROM ledger_account WHERE id=? AND owner_ref=? "
                + "AND currency='USD' AND participant_id=? AND customer_id IS NULL "
                + "AND posted_balance_minor-reserved_balance_minor>=?";
        try (var connection = DriverManager.getConnection(databaseUrl, user, password);
             var statement = connection.prepareStatement(sql)) {
            statement.setObject(1, clearingAccountId);
            statement.setString(2, ownerRef);
            statement.setString(3, participant);
            statement.setLong(4, AMOUNT);
            try (var result = statement.executeQuery()) {
                assertTrue(result.next() && result.getInt(1) == 1,
                        participant + " QR clearing account must be provisioned and funded");
            }
        }
    }

    private static void requireSierraQrClearingAccount() throws Exception {
        String databaseUrl = requiredEnv("SIERRA_DB_URL", "jdbc:postgresql://sierra-db:5432/cholopay_sierra");
        requireQrClearingAccount(databaseUrl, UUID.fromString("00000000-0000-0000-0000-000000000014"),
                "synthetic-qr-interbank-clearing-sierra", "BANCO_SIERRA");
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
