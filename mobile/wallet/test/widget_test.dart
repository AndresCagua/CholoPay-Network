import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:cholopay_wallet/cholokey_payment_client.dart';
import 'package:cholopay_wallet/main.dart';
import 'package:cholopay_wallet/obligations_client.dart';
import 'package:cholopay_wallet/wallet_auth_client.dart';
import 'package:cholopay_wallet/wallet_payment_attempt_store.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';

class MemoryPaymentAttemptStore implements WalletPaymentAttemptStore {
  MemoryPaymentAttemptStore({this.events});

  final List<String>? events;
  final Map<String, WalletPaymentAttempt> values = {};
  bool failSave = false;
  bool failClear = false;
  bool failLoad = false;

  @override
  Future<WalletPaymentAttempt?> load(String sessionId) async {
    if (failLoad) throw StateError('secure storage read unavailable');
    return values[sessionId];
  }
  @override
  Future<void> save(String sessionId, WalletPaymentAttempt attempt) async {
    if (failSave) throw StateError('secure storage unavailable');
    values[sessionId] = attempt;
    events?.add('durable-save-ack');
  }

  @override
  Future<void> clear(String sessionId) async {
    if (failClear) throw StateError('secure storage cleanup unavailable');
    values.remove(sessionId);
  }
}

class FakeCholoKeyPaymentsClient implements CholoKeyPaymentsClient {
  FakeCholoKeyPaymentsClient({
    this.events,
    this.paymentErrors = const [],
    this.paymentResult,
    this.accountErrors = const [],
    this.accounts = const [
      WalletPaymentAccount(
        id: '11111111-1111-4111-8111-111111111111',
        currency: 'USD',
        balanceMinor: 1200,
        availableBalanceMinor: 1100,
      ),
    ],
  });

  final List<String>? events;
  final List<Exception> paymentErrors;
  final List<Exception> accountErrors;
  final QrPaymentResult? paymentResult;
  final List<String> fetchedTokens = [];
  final List<PaymentCall> paymentCalls = [];
  final List<WalletPaymentAccount> accounts;
  Completer<List<WalletPaymentAccount>>? deferredAccountFetch;

  @override
  Future<String> fetchWalletSessionId({required String customerToken}) async =>
      customerToken == 'identity-b' ? 'bank-session-b' : 'bank-session-a';

  @override
  Future<QrPaymentPreview> previewQr({
    required String customerToken,
    required String payload,
  }) async => QrPaymentPreview(
    ownerParticipantId: 'owner-1',
    qrKeyId: 'key-1',
    payloadHash: 'a' * 64,
    owner: 'Banco Costa',
    recipient: '•••• 1234',
    kind: 'DYNAMIC',
    amountMinor: 250,
    currency: 'USD',
  );

  @override
  Future<List<WalletPaymentAccount>> fetchAccounts({
    required String customerToken,
  }) async {
    fetchedTokens.add(customerToken);
    if (accountErrors.isNotEmpty) throw accountErrors.removeAt(0);
    final deferred = deferredAccountFetch;
    if (deferred != null) return deferred.future;
    return List<WalletPaymentAccount>.of(accounts);
  }

  @override
  Future<QrPaymentResult> payQr({
    required String customerToken,
    required String sourceAccountId,
    required String payload,
    int? amountMinor,
    required String idempotencyKey,
  }) async {
    events?.add('payment-post');
    paymentCalls.add(
      PaymentCall(
        customerToken: customerToken,
        sourceAccountId: sourceAccountId,
        payload: payload,
        amountMinor: amountMinor,
        idempotencyKey: idempotencyKey,
      ),
    );
    if (paymentErrors.isNotEmpty) throw paymentErrors.removeAt(0);
    return paymentResult ??
        const QrPaymentResult(
          transferId: '22222222-2222-4222-8222-222222222222',
          eventId: '33333333-3333-4333-8333-333333333333',
          state: 'PENDING',
          amountMinor: 250,
          currency: 'USD',
          reference: 'pedido-1',
        );
  }
}

class DeferredAccountsClient implements CholoKeyPaymentsClient {
  final List<String> fetchedTokens = [];
  final List<Completer<List<WalletPaymentAccount>>> pending = [];

  @override
  Future<String> fetchWalletSessionId({required String customerToken}) async =>
      'bank-session-a';

  @override
  Future<List<WalletPaymentAccount>> fetchAccounts({
    required String customerToken,
  }) {
    fetchedTokens.add(customerToken);
    final completer = Completer<List<WalletPaymentAccount>>();
    pending.add(completer);
    return completer.future;
  }

  @override
  Future<QrPaymentPreview> previewQr({
    required String customerToken,
    required String payload,
  }) => throw UnimplementedError();

  @override
  Future<QrPaymentResult> payQr({
    required String customerToken,
    required String sourceAccountId,
    required String payload,
    int? amountMinor,
    required String idempotencyKey,
  }) => throw UnimplementedError();
}

class PaymentCall {
  const PaymentCall({
    required this.customerToken,
    required this.sourceAccountId,
    required this.payload,
    required this.amountMinor,
    required this.idempotencyKey,
  });

  final String customerToken;
  final String sourceAccountId;
  final String payload;
  final int? amountMinor;
  final String idempotencyKey;
}

class _RotatingWalletAuthClient implements WalletAuthClient {
  _RotatingWalletAuthClient(this.tokens);

  final List<String> tokens;
  int _next = 0;

  @override
  Future<String?> signIn() async => tokens[_next++];

  @override
  Future<String?> refreshAccessToken() async => tokens[_next - 1];

  @override
  Future<void> signOut() async {}
}

class FakeWalletAuthClient implements WalletAuthClient {
  FakeWalletAuthClient({
    this.token = 'oidc-access-token',
    this.refreshedToken,
    this.pendingRefresh,
  });

  final String token;
  final String? refreshedToken;
  int signInCalls = 0;
  int refreshCalls = 0;
  int signOutCalls = 0;

  @override
  Future<String?> signIn() async {
    signInCalls++;
    return token;
  }

  final Completer<String?>? pendingRefresh;

  @override
  Future<String?> refreshAccessToken() async {
    refreshCalls++;
    return pendingRefresh?.future ?? refreshedToken ?? token;
  }

  @override
  Future<void> signOut() async {
    signOutCalls++;
  }
}

Future<void> reviewQr(WidgetTester tester) async {
  final button = find.byKey(const Key('preview-qr'));
  await tester.ensureVisible(button);
  await tester.tap(button);
  await tester.pumpAndSettle();
}

Future<void> signInWallet(WidgetTester tester) async {
  await tester.tap(find.byKey(const Key('wallet-sign-in')));
  await tester.pumpAndSettle();
}

void main() {
  setUp(() {
    FlutterSecureStorage.setMockInitialValues({});
    const channel = MethodChannel('cholopay/wallet_attempts');
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'read') return null;
      return true;
    });
  });
  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(const MethodChannel('cholopay/wallet_attempts'), null);
  });
  testWidgets(
    'inicia sesión OIDC y carga cuentas automáticamente sin pedir token',
    (tester) async {
      final auth = FakeWalletAuthClient();
      final client = FakeCholoKeyPaymentsClient();
      await tester.pumpWidget(
        CholoPayWalletApp(
          walletAuthClient: auth,
          choloKeyPaymentsClient: client,
        ),
      );
      await tester.pumpAndSettle();
      expect(find.byKey(const Key('customer-token')), findsNothing);
      expect(find.byKey(const Key('load-customer-accounts')), findsNothing);
      await signInWallet(tester);
      expect(auth.signInCalls, 1);
      expect(client.fetchedTokens, ['oidc-access-token']);
      expect(find.byKey(const Key('account-selector')), findsOneWidget);
      expect(find.byKey(const Key('wallet-sign-out')), findsOneWidget);
    },
  );

  testWidgets('cancelar autenticación deja la sesión cerrada', (tester) async {
    final auth = FakeWalletAuthClient(token: '');
    final client = FakeCholoKeyPaymentsClient();
    await tester.pumpWidget(
      CholoPayWalletApp(walletAuthClient: auth, choloKeyPaymentsClient: client),
    );
    await tester.pumpAndSettle();
    await signInWallet(tester);
    expect(find.byKey(const Key('wallet-sign-in')), findsOneWidget);
    expect(find.byKey(const Key('account-selector')), findsNothing);
    expect(client.fetchedTokens, isEmpty);
  });

  testWidgets(
    'muestra obligaciones sintéticas participant-scoped y simula su pago',
    (tester) async {
      await tester.pumpWidget(
        const CholoPayWalletApp(
          obligationsClient: SyntheticObligationsClient(
            obligations: syntheticObligations,
          ),
        ),
      );
      await tester.pumpAndSettle();
      await tester.drag(find.byType(ListView), const Offset(0, -550));
      await tester.pumpAndSettle();
      expect(find.text('Obligaciones sintéticas'), findsOneWidget);
      expect(find.text('Luz sintética'), findsOneWidget);
      expect(find.text('Matrícula sintética'), findsOneWidget);
      expect(find.textContaining('Participante COSTA'), findsNWidgets(2));
      await tester.tap(find.byKey(const Key('pay-obligation-bill-light-001')));
      await tester.pumpAndSettle();
      expect(find.text('Pago iniciado: PENDING'), findsOneWidget);
    },
  );

  testWidgets('muestra error explícito al fallar la consulta de obligaciones', (
    tester,
  ) async {
    await tester.pumpWidget(
      CholoPayWalletApp(
        obligationsClient: SyntheticObligationsClient(
          failure: Exception('gateway caído'),
        ),
      ),
    );
    await tester.pumpAndSettle();
    await tester.drag(find.byType(ListView), const Offset(0, -550));
    await tester.pumpAndSettle();
    expect(
      find.text('No se pudieron consultar las obligaciones'),
      findsOneWidget,
    );
    expect(find.text('gateway caído'), findsOneWidget);
  });

  testWidgets('muestra estado vacío explícito sin inventar obligaciones', (
    tester,
  ) async {
    await tester.pumpWidget(
      const CholoPayWalletApp(
        obligationsClient: SyntheticObligationsClient(
          obligations: <Obligation>[],
        ),
      ),
    );
    await tester.pumpAndSettle();
    await tester.drag(find.byType(ListView), const Offset(0, -550));
    await tester.pumpAndSettle();
    expect(find.text('No hay obligaciones abiertas'), findsOneWidget);
    expect(find.text('Luz sintética'), findsNothing);
  });

  testWidgets('no habilita pagos reales sin configurar el proxy de API', (
    tester,
  ) async {
    await tester.pumpWidget(const CholoPayWalletApp());
    await tester.pumpAndSettle();
    expect(find.text('Pago CholoKey/QR'), findsOneWidget);
    expect(find.textContaining('API sin configurar'), findsOneWidget);
    expect(
      tester
          .widget<FilledButton>(find.byKey(const Key('preview-qr')))
          .onPressed,
      isNull,
    );
  });

  testWidgets(
    'carga cuentas mediante login OIDC y selecciona una cuenta propia',
    (tester) async {
      final auth = FakeWalletAuthClient(token: 'customer-token');
      final client = FakeCholoKeyPaymentsClient();
      await tester.pumpWidget(
        CholoPayWalletApp(
          walletAuthClient: auth,
          choloKeyPaymentsClient: client,
        ),
      );
      await tester.pumpAndSettle();
      await signInWallet(tester);
      expect(client.fetchedTokens, ['customer-token']);
      expect(find.byKey(const Key('account-selector')), findsOneWidget);
      expect(find.textContaining('•••• 1111'), findsOneWidget);
    },
  );

  testWidgets(
    'envía QR con cuenta autenticada y muestra PENDING como pendiente',
    (tester) async {
      final client = FakeCholoKeyPaymentsClient();
      await tester.pumpWidget(
        CholoPayWalletApp(
          walletAuthClient: FakeWalletAuthClient(token: 'customer-token'),
          choloKeyPaymentsClient: client,
        ),
      );
      await tester.pumpAndSettle();
      await signInWallet(tester);
      expect(find.bySemanticsIdentifier('wallet-qr-payload'), findsOneWidget);
      await tester.enterText(
        find.byKey(const Key('qr-payload')),
        'cholokey.qr.v1.dynamic-payload',
      );
      await tester.enterText(find.byKey(const Key('qr-amount')), '2.50');
      await tester.drag(find.byType(ListView), const Offset(0, -350));
      await tester.pumpAndSettle();
      expect(find.bySemanticsIdentifier('wallet-qr-preview'), findsOneWidget);
      await reviewQr(tester);
      expect(find.bySemanticsIdentifier('wallet-qr-confirm'), findsOneWidget);
      await tester.tap(find.byKey(const Key('submit-qr-payment')));
      await tester.pumpAndSettle();
      expect(client.paymentCalls, hasLength(1));
      expect(client.paymentCalls.single.customerToken, 'customer-token');
      expect(
        client.paymentCalls.single.sourceAccountId,
        '11111111-1111-4111-8111-111111111111',
      );
      expect(
        client.paymentCalls.single.payload,
        'cholokey.qr.v1.dynamic-payload',
      );
      expect(client.paymentCalls.single.amountMinor, 250);
      expect(
        client.paymentCalls.single.idempotencyKey,
        startsWith('wallet-qr-'),
      );
      expect(
        find.text('Estado informado por el banco: PENDING'),
        findsOneWidget,
      );
      expect(find.text('Pago interbancario pendiente'), findsOneWidget);
    },
  );

  testWidgets(
    'la revisión autoritativa muestra destinatario y se invalida al editar el QR',
    (tester) async {
      final client = FakeCholoKeyPaymentsClient();
      await tester.pumpWidget(
        CholoPayWalletApp(
          walletAuthClient: FakeWalletAuthClient(token: 'customer-token'),
          choloKeyPaymentsClient: client,
        ),
      );
      await tester.pumpAndSettle();
      await signInWallet(tester);
      await tester.enterText(find.byKey(const Key('qr-payload')), 'qr-first');
      await reviewQr(tester);
      expect(find.text('Destinatario verificado: •••• 1234'), findsOneWidget);
      expect(find.text('Banco: Banco Costa'), findsOneWidget);
      expect(find.byKey(const Key('submit-qr-payment')), findsOneWidget);
      await tester.tap(find.byKey(const Key('edit-qr-review')));
      await tester.pumpAndSettle();
      await tester.enterText(find.byKey(const Key('qr-payload')), 'qr-edited');
      await tester.pumpAndSettle();
      expect(find.byKey(const Key('submit-qr-payment')), findsNothing);
      expect(find.byKey(const Key('preview-qr')), findsOneWidget);
    },
  );

  testWidgets('muestra rechazo sin presentarlo como pendiente', (tester) async {
    final client = FakeCholoKeyPaymentsClient(
      paymentResult: const QrPaymentResult(
        transferId: '22222222-2222-4222-8222-222222222222',
        eventId: '33333333-3333-4333-8333-333333333333',
        state: 'REJECTED',
        amountMinor: 250,
        currency: 'USD',
      ),
    );
    await tester.pumpWidget(
      CholoPayWalletApp(
        walletAuthClient: FakeWalletAuthClient(token: 'customer-token'),
        choloKeyPaymentsClient: client,
      ),
    );
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(
      find.byKey(const Key('qr-payload')),
      'cholokey.qr.v1.rejected',
    );
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await reviewQr(tester);
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    expect(find.text('Pago rechazado'), findsOneWidget);
    expect(find.text('Pago interbancario pendiente'), findsNothing);
  });

  testWidgets('ignora una carga de cuentas obsoleta tras cerrar sesión', (
    tester,
  ) async {
    final client = DeferredAccountsClient();
    final auth = FakeWalletAuthClient(token: 'token-a');
    await tester.pumpWidget(
      CholoPayWalletApp(walletAuthClient: auth, choloKeyPaymentsClient: client),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('wallet-sign-in')));
    await tester.pump();
    expect(client.fetchedTokens, ['token-a']);
    await tester.tap(find.byKey(const Key('wallet-sign-out')));
    await tester.pump();
    client.pending.single.complete(const [
      WalletPaymentAccount(
        id: 'stale-account',
        currency: 'USD',
        balanceMinor: 100,
        availableBalanceMinor: 100,
      ),
    ]);
    await tester.pump();
    expect(find.textContaining('stale-account'), findsNothing);
    expect(find.byKey(const Key('wallet-sign-in')), findsOneWidget);
  });

  testWidgets(
    'conserva payload y clave tras resultado incierto seguido de 4xx',
    (tester) async {
      final client = FakeCholoKeyPaymentsClient(
        paymentErrors: [
          Exception('timeout'),
          const WalletHttpException(422, 'QR rechazado'),
        ],
      );
      await tester.pumpWidget(
        CholoPayWalletApp(
          walletAuthClient: FakeWalletAuthClient(token: 'customer-token'),
          choloKeyPaymentsClient: client,
        ),
      );
      await tester.pumpAndSettle();
      await signInWallet(tester);
      await tester.enterText(
        find.byKey(const Key('qr-payload')),
        'cholokey.qr.v1.retry-after-4xx',
      );
      await tester.enterText(find.byKey(const Key('qr-amount')), '2.50');
      await tester.drag(find.byType(ListView), const Offset(0, -350));
      await tester.pumpAndSettle();
      await reviewQr(tester);
      await tester.tap(find.byKey(const Key('submit-qr-payment')));
      await tester.pumpAndSettle();
      final firstCall = client.paymentCalls.single;
      await tester.tap(find.byKey(const Key('submit-qr-payment')));
      await tester.pumpAndSettle();
      expect(client.paymentCalls, hasLength(2));
      expect(client.paymentCalls[1].customerToken, firstCall.customerToken);
      expect(client.paymentCalls[1].sourceAccountId, firstCall.sourceAccountId);
      expect(client.paymentCalls[1].payload, firstCall.payload);
      expect(client.paymentCalls[1].amountMinor, firstCall.amountMinor);
      expect(client.paymentCalls[1].idempotencyKey, firstCall.idempotencyKey);
      expect(
        find.textContaining('Reintenta con la misma clave'),
        findsOneWidget,
      );
    },
  );

  const expiredQrProblem = '{"type":"https://api.cholopay.dev/problems/payload_expired",'
      '"title":"Solicitud no válida","status":409,"detail":"El pago QR no está disponible",'
      '"code":"payload_expired"}';

  for (final (label, body, terminal) in [
    ('same-key expiry', expiredQrProblem, true),
    ('generic conflict', '{}', false),
    ('invalid JSON', 'payload_expired', false),
    ('incomplete problem', '{"status":409,"code":"payload_expired"}', false),
    ('other conflict', '{"status":409,"code":"idempotency_conflict"}', false),
  ]) {
    testWidgets('QR 409: $label', (tester) async {
      final store = MemoryPaymentAttemptStore();
      if (terminal) {
        store.values['bank-session-a'] = const WalletPaymentAttempt(
          sourceAccountId: '11111111-1111-4111-8111-111111111111',
          payload: 'saved-qr',
          amountMinor: 250,
          idempotencyKey: 'original-key',
        );
      }
      final client = FakeCholoKeyPaymentsClient(
        paymentErrors: [WalletHttpException(409, body)],
      );
      await tester.pumpWidget(CholoPayWalletApp(
        walletAuthClient: FakeWalletAuthClient(),
        choloKeyPaymentsClient: client,
        paymentAttemptStore: store,
      ));
      await tester.pumpAndSettle();
      await signInWallet(tester);
      if (!terminal) {
        await tester.enterText(find.byKey(const Key('qr-payload')), 'saved-qr');
        await reviewQr(tester);
      }
      final submit = find.byKey(const Key('submit-qr-payment'));
      await tester.ensureVisible(submit);
      await tester.tap(submit);
      await tester.pumpAndSettle();
      final sent = client.paymentCalls.single;
      expect(sent.payload, 'saved-qr');
      if (terminal) {
        expect(sent.idempotencyKey, 'original-key');
        expect(sent.amountMinor, 250);
        expect(store.values, isEmpty);
        expect(find.textContaining('Reintenta con la misma clave'), findsNothing);
      } else {
        expect(store.values['bank-session-a']?.payload, sent.payload);
        expect(store.values['bank-session-a']?.idempotencyKey, sent.idempotencyKey);
        expect(find.textContaining('Reintenta con la misma clave'), findsOneWidget);
      }
    });
  }

  testWidgets('conserva UNKNOWN y ofrece reintento con la misma clave', (
    tester,
  ) async {
    final client = FakeCholoKeyPaymentsClient(
      paymentResult: const QrPaymentResult(
        transferId: '22222222-2222-4222-8222-222222222222',
        eventId: '33333333-3333-4333-8333-333333333333',
        state: 'UNKNOWN_PENDING_RECONCILIATION',
        amountMinor: 250,
        currency: 'USD',
      ),
    );
    await tester.pumpWidget(
      CholoPayWalletApp(
        walletAuthClient: FakeWalletAuthClient(token: 'customer-token'),
        choloKeyPaymentsClient: client,
      ),
    );
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(
      find.byKey(const Key('qr-payload')),
      'cholokey.qr.v1.unknown',
    );
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await reviewQr(tester);
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    expect(
      find.text('Pago interbancario pendiente de conciliación'),
      findsOneWidget,
    );
    expect(find.byKey(const Key('retry-qr-payment')), findsOneWidget);
    final firstKey = client.paymentCalls.single.idempotencyKey;
    await tester.drag(find.byType(ListView), const Offset(0, -400));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('retry-qr-payment')));
    await tester.pumpAndSettle();
    expect(client.paymentCalls, hasLength(2));
    expect(client.paymentCalls[1].idempotencyKey, firstKey);
    expect(client.paymentCalls[1].payload, 'cholokey.qr.v1.unknown');
  });

  testWidgets(
    'no reintenta un intento incierto si la cuenta ya no está autorizada',
    (tester) async {
      final accounts = <WalletPaymentAccount>[
        const WalletPaymentAccount(
          id: '11111111-1111-4111-8111-111111111111',
          currency: 'USD',
          balanceMinor: 1200,
          availableBalanceMinor: 1100,
        ),
      ];
      final client = FakeCholoKeyPaymentsClient(
        paymentErrors: [Exception('timeout')],
        accounts: accounts,
      );
      await tester.pumpWidget(
        CholoPayWalletApp(
          walletAuthClient: FakeWalletAuthClient(token: 'customer-token'),
          choloKeyPaymentsClient: client,
        ),
      );
      await tester.pumpAndSettle();
      await signInWallet(tester);
      await tester.enterText(
        find.byKey(const Key('qr-payload')),
        'cholokey.qr.v1.account-revoked',
      );
      await tester.drag(find.byType(ListView), const Offset(0, -350));
      await tester.pumpAndSettle();
      await reviewQr(tester);
      await tester.tap(find.byKey(const Key('submit-qr-payment')));
      await tester.pumpAndSettle();
      expect(client.paymentCalls, hasLength(1));
      accounts
        ..clear()
        ..add(
          const WalletPaymentAccount(
            id: 'different-account',
            currency: 'USD',
            balanceMinor: 1200,
            availableBalanceMinor: 1100,
          ),
        );
      await tester.drag(find.byType(ListView), const Offset(0, -400));
      await tester.pumpAndSettle();
      await tester.tap(find.byKey(const Key('submit-qr-payment')));
      await tester.pumpAndSettle();
      expect(client.paymentCalls, hasLength(1));
      expect(client.fetchedTokens, hasLength(2));
      expect(find.byKey(const Key('payment-error')), findsOneWidget);
    },
  );

  testWidgets('rechazo 4xx inicial permite iniciar una solicitud nueva', (
    tester,
  ) async {
    final client = FakeCholoKeyPaymentsClient(
      paymentErrors: [const WalletHttpException(422, 'QR rechazado')],
    );
    await tester.pumpWidget(
      CholoPayWalletApp(
        walletAuthClient: FakeWalletAuthClient(token: 'customer-token'),
        choloKeyPaymentsClient: client,
      ),
    );
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(
      find.byKey(const Key('qr-payload')),
      'cholokey.qr.v1.initial-rejection',
    );
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await reviewQr(tester);
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    expect(find.text('Verificar y revisar QR'), findsOneWidget);
    expect(find.textContaining('QR rechazado'), findsOneWidget);
    expect(
      tester.widget<TextField>(find.byKey(const Key('qr-payload'))).readOnly,
      isFalse,
    );
  });

  testWidgets(
    'retry tras resultado incierto conserva payload y clave de idempotencia',
    (tester) async {
      final client = FakeCholoKeyPaymentsClient(
        paymentErrors: [Exception('timeout')],
      );
      await tester.pumpWidget(
        CholoPayWalletApp(
          walletAuthClient: FakeWalletAuthClient(token: 'customer-token'),
          choloKeyPaymentsClient: client,
        ),
      );
      await tester.pumpAndSettle();
      await signInWallet(tester);
      await tester.enterText(
        find.byKey(const Key('qr-payload')),
        'cholokey.qr.v1.retry-payload',
      );
      await tester.drag(find.byType(ListView), const Offset(0, -350));
      await tester.pumpAndSettle();
      await reviewQr(tester);
      await tester.tap(find.byKey(const Key('submit-qr-payment')));
      await tester.pumpAndSettle();
      expect(find.text('Reintentar con la misma clave'), findsOneWidget);
      final firstKey = client.paymentCalls.single.idempotencyKey;
      await tester.drag(find.byType(ListView), const Offset(0, -350));
      await tester.pumpAndSettle();
      await tester.tap(find.byKey(const Key('submit-qr-payment')));
      await tester.pumpAndSettle();
      expect(client.paymentCalls, hasLength(2));
      expect(client.paymentCalls[1].idempotencyKey, firstKey);
      expect(client.paymentCalls[1].payload, 'cholokey.qr.v1.retry-payload');
      expect(
        find.text('Estado informado por el banco: PENDING'),
        findsOneWidget,
      );
    },
  );

  testWidgets(
    'restaura intento incierto tras reinicio solo para la misma sesión bancaria',
    (tester) async {
      final store = MemoryPaymentAttemptStore();
      store.values['bank-session-a'] = const WalletPaymentAttempt(
        sourceAccountId: '11111111-1111-4111-8111-111111111111',
        payload: 'saved-qr',
        amountMinor: 250,
        idempotencyKey: 'original-key',
      );
      final client = FakeCholoKeyPaymentsClient();
      await tester.pumpWidget(
        CholoPayWalletApp(
          key: const ValueKey('first-app'),
          walletAuthClient: FakeWalletAuthClient(token: 'identity-a'),
          choloKeyPaymentsClient: client,
          paymentAttemptStore: store,
        ),
      );
      await tester.pumpAndSettle();
      await signInWallet(tester);
      expect(
        find.text('saved-qr'),
        findsOneWidget,
      ); // Restored only after bank session lookup.
      expect(find.byKey(const Key('submit-qr-payment')), findsOneWidget);
      await tester.tap(find.byKey(const Key('submit-qr-payment')));
      await tester.pumpAndSettle();
      expect(client.paymentCalls.single.payload, 'saved-qr');
      expect(client.paymentCalls.single.idempotencyKey, 'original-key');

      final other = MemoryPaymentAttemptStore()..values.addAll(store.values);
      final otherClient = FakeCholoKeyPaymentsClient();
      await tester.pumpWidget(
        CholoPayWalletApp(
          key: const ValueKey('second-app'),
          walletAuthClient: FakeWalletAuthClient(token: 'identity-b'),
          choloKeyPaymentsClient: otherClient,
          paymentAttemptStore: other,
        ),
      );
      await tester.pumpAndSettle();
      await signInWallet(tester);
      expect(find.text('Reintentar con la misma clave'), findsNothing);
      expect(otherClient.paymentCalls, isEmpty);
    },
  );

  for (final terminalResult in <QrPaymentResult>[
    const QrPaymentResult(
      transferId: 'completed-transfer',
      eventId: null,
      state: 'COMPLETED',
      journalId: 'journal-1',
      amountMinor: 250,
      currency: 'USD',
    ),
    const QrPaymentResult(
      transferId: 'rejected-transfer',
      eventId: null,
      state: 'REJECTED',
      amountMinor: 250,
      currency: 'USD',
    ),
  ]) {
    testWidgets(
      'keeps ${terminalResult.state} visible when secure cleanup fails',
      (tester) async {
        final store = MemoryPaymentAttemptStore()..failClear = true;
        final client = FakeCholoKeyPaymentsClient(
          paymentResult: terminalResult,
        );
        await tester.pumpWidget(
          CholoPayWalletApp(
            walletAuthClient: FakeWalletAuthClient(),
            choloKeyPaymentsClient: client,
            paymentAttemptStore: store,
          ),
        );
        await tester.pumpAndSettle();
        await signInWallet(tester);
        await tester.enterText(
          find.byKey(const Key('qr-payload')),
          'terminal-qr',
        );
        await tester.drag(find.byType(ListView), const Offset(0, -350));
        await tester.pumpAndSettle();
        await reviewQr(tester);
        await tester.tap(find.byKey(const Key('submit-qr-payment')));
        await tester.pumpAndSettle();

        expect(
          find.text('Estado informado por el banco: ${terminalResult.state}'),
          findsOneWidget,
        );
        expect(
          find.byKey(const Key('payment-cleanup-warning')),
          findsOneWidget,
        );
        expect(
          find.textContaining('No se confirmó el resultado'),
          findsNothing,
        );
        expect(find.byKey(const Key('retry-payment-cleanup')), findsOneWidget);
        expect(
          store.values['bank-session-a']?.idempotencyKey,
          client.paymentCalls.single.idempotencyKey,
        );
        expect(find.byKey(const Key('new-qr-payment')), findsNothing);

        store.failClear = false;
        await tester.drag(find.byType(ListView), const Offset(0, -500));
        await tester.pumpAndSettle();
        await tester.tap(find.byKey(const Key('retry-payment-cleanup')));
        await tester.pumpAndSettle();
        expect(store.values, isEmpty);
        expect(
          find.text('Estado informado por el banco: ${terminalResult.state}'),
          findsOneWidget,
        );
        expect(find.byKey(const Key('payment-cleanup-warning')), findsNothing);
        expect(find.byKey(const Key('new-qr-payment')), findsOneWidget);
      },
    );
  }

  testWidgets('durable save acknowledgement precedes payment POST', (tester) async {
    final events = <String>[];
    final store = MemoryPaymentAttemptStore(events: events);
    final client = FakeCholoKeyPaymentsClient(events: events);
    await tester.pumpWidget(CholoPayWalletApp(
      walletAuthClient: FakeWalletAuthClient(),
      choloKeyPaymentsClient: client,
      paymentAttemptStore: store,
    ));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'ordered-qr');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await reviewQr(tester);
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    expect(events, ['durable-save-ack', 'payment-post']);
  });

  testWidgets('false native durable acknowledgement prevents payment POST', (tester) async {
    const channel = MethodChannel('cholopay/wallet_attempts');
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'read') return null;
      expect(call.method, 'write');
      return false;
    });
    addTearDown(() => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(channel, null));
    final client = FakeCholoKeyPaymentsClient();
    await tester.pumpWidget(CholoPayWalletApp(
      walletAuthClient: FakeWalletAuthClient(),
      choloKeyPaymentsClient: client,
      paymentAttemptStore: SecureWalletPaymentAttemptStore(channel: channel),
    ));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'must-not-send');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await reviewQr(tester);
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    expect(client.paymentCalls, isEmpty);
  });

  testWidgets('failure to persist blocks payment before send', (tester) async {
    final store = MemoryPaymentAttemptStore()..failSave = true;
    final client = FakeCholoKeyPaymentsClient();
    await tester.pumpWidget(
      CholoPayWalletApp(
        walletAuthClient: FakeWalletAuthClient(),
        choloKeyPaymentsClient: client,
        paymentAttemptStore: store,
      ),
    );
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'not-sent');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await reviewQr(tester);
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    expect(client.paymentCalls, isEmpty);
    expect(find.textContaining('El pago no se envió'), findsOneWidget);
  });

  testWidgets('PENDING conserva contexto seguro para replay posterior', (
    tester,
  ) async {
    final store = MemoryPaymentAttemptStore();
    final client = FakeCholoKeyPaymentsClient();
    await tester.pumpWidget(
      CholoPayWalletApp(
        walletAuthClient: FakeWalletAuthClient(),
        choloKeyPaymentsClient: client,
        paymentAttemptStore: store,
      ),
    );
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'pending-qr');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await reviewQr(tester);
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    expect(client.paymentCalls, hasLength(1));
    expect(store.values['bank-session-a']?.payload, 'pending-qr');
    expect(
      store.values['bank-session-a']?.idempotencyKey,
      client.paymentCalls.single.idempotencyKey,
    );
  });

  testWidgets(
    'transport timeout conserva intento seguro para replay posterior',
    (tester) async {
      final store = MemoryPaymentAttemptStore();
      final client = FakeCholoKeyPaymentsClient(
        paymentErrors: [Exception('timeout')],
      );
      await tester.pumpWidget(
        CholoPayWalletApp(
          walletAuthClient: FakeWalletAuthClient(),
          choloKeyPaymentsClient: client,
          paymentAttemptStore: store,
        ),
      );
      await tester.pumpAndSettle();
      await signInWallet(tester);
      await tester.enterText(
        find.byKey(const Key('qr-payload')),
        'uncertain-qr',
      );
      await tester.drag(find.byType(ListView), const Offset(0, -350));
      await tester.pumpAndSettle();
      await reviewQr(tester);
      await tester.tap(find.byKey(const Key('submit-qr-payment')));
      await tester.pumpAndSettle();
      expect(store.values['bank-session-a']?.payload, 'uncertain-qr');
      expect(
        store.values['bank-session-a']?.idempotencyKey,
        client.paymentCalls.single.idempotencyKey,
      );
    },
  );

  testWidgets(
    'un 503 después del refresh conserva sesión y permite reintentar',
    (tester) async {
      final auth = FakeWalletAuthClient(
        token: 'old-token',
        refreshedToken: 'new-token',
      );
      final client = FakeCholoKeyPaymentsClient(
        accountErrors: [
          const WalletHttpException(401, 'expired'),
          const WalletHttpException(503, 'unavailable'),
        ],
      );
      await tester.pumpWidget(
        CholoPayWalletApp(
          walletAuthClient: auth,
          choloKeyPaymentsClient: client,
        ),
      );
      await tester.pumpAndSettle();
      await signInWallet(tester);
      expect(find.byKey(const Key('wallet-sign-out')), findsOneWidget);
      expect(
        find.text('No se pudieron cargar las cuentas. Inténtalo de nuevo.'),
        findsOneWidget,
      );
      expect(
        find.text('La sesión venció. Inicia sesión de nuevo.'),
        findsNothing,
      );
      expect(client.fetchedTokens, ['old-token', 'new-token']);
      await tester.tap(find.text('Reintentar carga de cuentas'));
      await tester.pumpAndSettle();
      expect(client.fetchedTokens.last, 'new-token');
      expect(find.byKey(const Key('wallet-sign-out')), findsOneWidget);
    },
  );

  testWidgets(
    'una cuenta desconectada después del refresh conserva la sesión',
    (tester) async {
      final auth = FakeWalletAuthClient(
        token: 'old-token',
        refreshedToken: 'new-token',
      );
      final client = FakeCholoKeyPaymentsClient(
        accountErrors: [
          const WalletHttpException(401, 'expired'),
          Exception('connection lost'),
        ],
      );
      await tester.pumpWidget(
        CholoPayWalletApp(
          walletAuthClient: auth,
          choloKeyPaymentsClient: client,
        ),
      );
      await tester.pumpAndSettle();
      await signInWallet(tester);
      expect(find.byKey(const Key('wallet-sign-out')), findsOneWidget);
      expect(
        find.text('No se pudieron cargar las cuentas. Inténtalo de nuevo.'),
        findsOneWidget,
      );
      expect(
        find.text('La sesión venció. Inicia sesión de nuevo.'),
        findsNothing,
      );
    },
  );

  testWidgets(
    'refresh rechazado muestra expiración en la pantalla de sign-in',
    (tester) async {
      final auth = FakeWalletAuthClient(token: 'old-token', refreshedToken: '');
      final client = FakeCholoKeyPaymentsClient(
        accountErrors: [const WalletHttpException(401, 'expired')],
      );
      await tester.pumpWidget(
        CholoPayWalletApp(
          walletAuthClient: auth,
          choloKeyPaymentsClient: client,
        ),
      );
      await tester.pumpAndSettle();
      await signInWallet(tester);
      expect(find.byKey(const Key('wallet-sign-in')), findsOneWidget);
      expect(
        find.text('La sesión venció. Inicia sesión de nuevo.'),
        findsOneWidget,
      );
      expect(find.byKey(const Key('wallet-sign-out')), findsNothing);
    },
  );

  testWidgets('no conserva borrador de otra identidad cuando no hay intento guardado', (tester) async {
    final auth = _RotatingWalletAuthClient(['identity-a', 'identity-b']);
    final store = MemoryPaymentAttemptStore();
    await tester.pumpWidget(CholoPayWalletApp(
      walletAuthClient: auth,
      choloKeyPaymentsClient: FakeCholoKeyPaymentsClient(),
      paymentAttemptStore: store,
    ));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'private-draft-a');
    await tester.tap(find.byKey(const Key('wallet-sign-out')));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    expect(find.text('private-draft-a'), findsNothing);
    expect(tester.widget<TextField>(find.byKey(const Key('qr-payload'))).controller!.text, isEmpty);
    expect(find.text('Reintentar con la misma clave'), findsNothing);
  });

  testWidgets('serialize reintentos mientras se valida la cuenta', (tester) async {
    final client = FakeCholoKeyPaymentsClient(paymentErrors: [Exception('timeout')]);
    await tester.pumpWidget(CholoPayWalletApp(
      walletAuthClient: FakeWalletAuthClient(),
      choloKeyPaymentsClient: client,
      paymentAttemptStore: MemoryPaymentAttemptStore(),
    ));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'retry-race-qr');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await reviewQr(tester);
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    client.deferredAccountFetch = Completer<List<WalletPaymentAccount>>();
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pump();
    final authorizedFetches = client.fetchedTokens.length;
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pump();
    expect(client.fetchedTokens, hasLength(authorizedFetches));
    expect(tester.widget<FilledButton>(find.byKey(const Key('submit-qr-payment'))).onPressed, isNull);
  });

  testWidgets('fallo de limpieza tras 422 no deja el envío cargando', (tester) async {
    final store = MemoryPaymentAttemptStore()..failClear = true;
    final client = FakeCholoKeyPaymentsClient(
      paymentErrors: [const WalletHttpException(422, 'QR rechazado')],
    );
    await tester.pumpWidget(CholoPayWalletApp(
      walletAuthClient: FakeWalletAuthClient(),
      choloKeyPaymentsClient: client,
      paymentAttemptStore: store,
    ));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'rejected-qr');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await reviewQr(tester);
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('payment-error')), findsOneWidget);
    expect(find.byKey(const Key('submit-qr-payment')), findsOneWidget);
    expect(tester.widget<FilledButton>(find.byKey(const Key('submit-qr-payment'))).onPressed, isNull);
  });

  testWidgets('COMPLETED interbancario con evidencia es terminal', (tester) async {
    final store = MemoryPaymentAttemptStore();
    final client = FakeCholoKeyPaymentsClient(paymentResult: const QrPaymentResult(
      transferId: 'interbank-completed',
      eventId: 'event-1',
      state: 'COMPLETED',
      journalId: 'journal-1',
      amountMinor: 250,
      currency: 'USD',
    ));
    await tester.pumpWidget(CholoPayWalletApp(
      walletAuthClient: FakeWalletAuthClient(),
      choloKeyPaymentsClient: client,
      paymentAttemptStore: store,
    ));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'completed-qr');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await reviewQr(tester);
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    expect(find.text('Estado informado por el banco: COMPLETED'), findsOneWidget);
    expect(store.values, isEmpty);
    expect(find.byKey(const Key('new-qr-payment')), findsOneWidget);
  });

  testWidgets('PENDING no permite sustituir el intento por un pago nuevo', (tester) async {
    final store = MemoryPaymentAttemptStore();
    final client = FakeCholoKeyPaymentsClient(paymentResult: const QrPaymentResult(
      transferId: 'pending-transfer',
      eventId: 'event-pending',
      state: 'PENDING',
      amountMinor: 250,
      currency: 'USD',
    ));
    await tester.pumpWidget(CholoPayWalletApp(
      walletAuthClient: FakeWalletAuthClient(),
      choloKeyPaymentsClient: client,
      paymentAttemptStore: store,
    ));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'first-pending-qr');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await reviewQr(tester);
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    final key = store.values['bank-session-a']!.idempotencyKey;
    expect(find.byKey(const Key('new-qr-payment')), findsNothing);
    expect(find.byKey(const Key('retry-qr-payment')), findsOneWidget);
    expect(store.values['bank-session-a']!.payload, 'first-pending-qr');
    expect(store.values['bank-session-a']!.idempotencyKey, key);
  });

  testWidgets('fallo de lectura de intento no bloquea el acceso a cerrar sesión', (tester) async {
    final store = MemoryPaymentAttemptStore()..failLoad = true;
    final client = FakeCholoKeyPaymentsClient();
    await tester.pumpWidget(CholoPayWalletApp(
      walletAuthClient: FakeWalletAuthClient(),
      choloKeyPaymentsClient: client,
      paymentAttemptStore: store,
    ));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    expect(find.byKey(const Key('wallet-sign-out')), findsOneWidget);
    expect(find.byKey(const Key('wallet-sign-in')), findsNothing);
    expect(find.byKey(const Key('payment-error')), findsOneWidget);
    await tester.tap(find.byKey(const Key('wallet-sign-out')));
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('wallet-sign-in')), findsOneWidget);
    expect(client.paymentCalls, isEmpty);
  });

  testWidgets('refresh completado tras logout no restaura la sesión', (
    tester,
  ) async {
    final refresh = Completer<String?>();
    final auth = FakeWalletAuthClient(
      token: 'old-token',
      pendingRefresh: refresh,
    );
    final client = FakeCholoKeyPaymentsClient(
      accountErrors: [const WalletHttpException(401, 'expired')],
    );
    await tester.pumpWidget(
      CholoPayWalletApp(walletAuthClient: auth, choloKeyPaymentsClient: client),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('wallet-sign-in')));
    await tester.pump();
    await tester.tap(find.byKey(const Key('wallet-sign-out')));
    await tester.pump();
    refresh.complete('late-token');
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('wallet-sign-in')), findsOneWidget);
    expect(find.byKey(const Key('wallet-sign-out')), findsNothing);
    expect(client.fetchedTokens, ['old-token']);
  });

  testWidgets(
    'renueva access token vencido para cargar cuentas sin pedir token',
    (tester) async {
      final auth = FakeWalletAuthClient(
        token: 'expired-access-token',
        refreshedToken: 'renewed-access-token',
      );
      final client = FakeCholoKeyPaymentsClient(
        accountErrors: [const WalletHttpException(401, 'expired')],
      );
      await tester.pumpWidget(
        CholoPayWalletApp(
          walletAuthClient: auth,
          choloKeyPaymentsClient: client,
        ),
      );
      await tester.pumpAndSettle();
      await signInWallet(tester);
      expect(auth.refreshCalls, 1);
      expect(client.fetchedTokens, [
        'expired-access-token',
        'renewed-access-token',
      ]);
      expect(find.byKey(const Key('account-selector')), findsOneWidget);
    },
  );
}
