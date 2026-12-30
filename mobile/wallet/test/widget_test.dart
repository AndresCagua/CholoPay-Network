import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:cholopay_wallet/cholokey_payment_client.dart';
import 'package:cholopay_wallet/main.dart';
import 'package:cholopay_wallet/obligations_client.dart';
import 'package:cholopay_wallet/wallet_auth_client.dart';

class FakeCholoKeyPaymentsClient implements CholoKeyPaymentsClient {
  FakeCholoKeyPaymentsClient({this.paymentErrors = const [], this.paymentResult, this.accountErrors = const []});

  final List<Exception> paymentErrors;
  final List<Exception> accountErrors;
  final QrPaymentResult? paymentResult;
  final List<String> fetchedTokens = [];
  final List<PaymentCall> paymentCalls = [];
  final List<WalletPaymentAccount> accounts = const [
    WalletPaymentAccount(
      id: '11111111-1111-4111-8111-111111111111',
      currency: 'USD',
      balanceMinor: 1200,
      availableBalanceMinor: 1100,
    ),
  ];

  @override
  Future<List<WalletPaymentAccount>> fetchAccounts({required String customerToken}) async {
    fetchedTokens.add(customerToken);
    if (accountErrors.isNotEmpty) throw accountErrors.removeAt(0);
    return accounts;
  }

  @override
  Future<QrPaymentResult> payQr({
    required String customerToken,
    required String sourceAccountId,
    required String payload,
    int? amountMinor,
    required String idempotencyKey,
  }) async {
    paymentCalls.add(PaymentCall(
      customerToken: customerToken,
      sourceAccountId: sourceAccountId,
      payload: payload,
      amountMinor: amountMinor,
      idempotencyKey: idempotencyKey,
    ));
    if (paymentErrors.isNotEmpty) throw paymentErrors.removeAt(0);
    return paymentResult ?? const QrPaymentResult(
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
  Future<List<WalletPaymentAccount>> fetchAccounts({required String customerToken}) {
    fetchedTokens.add(customerToken);
    final completer = Completer<List<WalletPaymentAccount>>();
    pending.add(completer);
    return completer.future;
  }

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

class FakeWalletAuthClient implements WalletAuthClient {
  FakeWalletAuthClient({this.token = 'oidc-access-token', this.refreshedToken, this.pendingRefresh});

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

Future<void> signInWallet(WidgetTester tester) async {
  await tester.tap(find.byKey(const Key('wallet-sign-in')));
  await tester.pumpAndSettle();
}

void main() {
  testWidgets('inicia sesión OIDC y carga cuentas automáticamente sin pedir token', (tester) async {
    final auth = FakeWalletAuthClient();
    final client = FakeCholoKeyPaymentsClient();
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: auth, choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('customer-token')), findsNothing);
    expect(find.byKey(const Key('load-customer-accounts')), findsNothing);
    await signInWallet(tester);
    expect(auth.signInCalls, 1);
    expect(client.fetchedTokens, ['oidc-access-token']);
    expect(find.byKey(const Key('account-selector')), findsOneWidget);
    expect(find.byKey(const Key('wallet-sign-out')), findsOneWidget);
  });

  testWidgets('cancelar autenticación deja la sesión cerrada', (tester) async {
    final auth = FakeWalletAuthClient(token: '');
    final client = FakeCholoKeyPaymentsClient();
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: auth, choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    expect(find.byKey(const Key('wallet-sign-in')), findsOneWidget);
    expect(find.byKey(const Key('account-selector')), findsNothing);
    expect(client.fetchedTokens, isEmpty);
  });

  testWidgets('muestra obligaciones sintéticas participant-scoped y simula su pago', (tester) async {
    await tester.pumpWidget(const CholoPayWalletApp(obligationsClient: SyntheticObligationsClient(obligations: syntheticObligations)));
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
  });

  testWidgets('muestra error explícito al fallar la consulta de obligaciones', (tester) async {
    await tester.pumpWidget(CholoPayWalletApp(obligationsClient: SyntheticObligationsClient(failure: Exception('gateway caído'))));
    await tester.pumpAndSettle();
    await tester.drag(find.byType(ListView), const Offset(0, -550));
    await tester.pumpAndSettle();
    expect(find.text('No se pudieron consultar las obligaciones'), findsOneWidget);
    expect(find.text('gateway caído'), findsOneWidget);
  });

  testWidgets('muestra estado vacío explícito sin inventar obligaciones', (tester) async {
    await tester.pumpWidget(const CholoPayWalletApp(obligationsClient: SyntheticObligationsClient(obligations: <Obligation>[])));
    await tester.pumpAndSettle();
    await tester.drag(find.byType(ListView), const Offset(0, -550));
    await tester.pumpAndSettle();
    expect(find.text('No hay obligaciones abiertas'), findsOneWidget);
    expect(find.text('Luz sintética'), findsNothing);
  });

  testWidgets('no habilita pagos reales sin configurar el proxy de API', (tester) async {
    await tester.pumpWidget(const CholoPayWalletApp());
    await tester.pumpAndSettle();
    expect(find.text('Pago CholoKey/QR'), findsOneWidget);
    expect(find.textContaining('API sin configurar'), findsOneWidget);
    expect(tester.widget<FilledButton>(find.byKey(const Key('submit-qr-payment'))).onPressed, isNull);
  });

  testWidgets('carga cuentas mediante login OIDC y selecciona una cuenta propia', (tester) async {
    final auth = FakeWalletAuthClient(token: 'customer-token');
    final client = FakeCholoKeyPaymentsClient();
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: auth, choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    expect(client.fetchedTokens, ['customer-token']);
    expect(find.byKey(const Key('account-selector')), findsOneWidget);
    expect(find.textContaining('•••• 1111'), findsOneWidget);
  });

  testWidgets('envía QR con cuenta autenticada y muestra PENDING como pendiente', (tester) async {
    final client = FakeCholoKeyPaymentsClient();
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: FakeWalletAuthClient(token: 'customer-token'), choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'cholokey.qr.v1.dynamic-payload');
    await tester.enterText(find.byKey(const Key('qr-amount')), '2.50');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    expect(client.paymentCalls, hasLength(1));
    expect(client.paymentCalls.single.customerToken, 'customer-token');
    expect(client.paymentCalls.single.sourceAccountId, '11111111-1111-4111-8111-111111111111');
    expect(client.paymentCalls.single.payload, 'cholokey.qr.v1.dynamic-payload');
    expect(client.paymentCalls.single.amountMinor, 250);
    expect(client.paymentCalls.single.idempotencyKey, startsWith('wallet-qr-'));
    expect(find.text('Estado informado por el banco: PENDING'), findsOneWidget);
    expect(find.text('Pago interbancario pendiente'), findsOneWidget);
  });

  testWidgets('muestra rechazo sin presentarlo como pendiente', (tester) async {
    final client = FakeCholoKeyPaymentsClient(paymentResult: const QrPaymentResult(transferId: '22222222-2222-4222-8222-222222222222', eventId: '33333333-3333-4333-8333-333333333333', state: 'REJECTED', amountMinor: 250, currency: 'USD'));
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: FakeWalletAuthClient(token: 'customer-token'), choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'cholokey.qr.v1.rejected');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    expect(find.text('Pago rechazado'), findsOneWidget);
    expect(find.text('Pago interbancario pendiente'), findsNothing);
  });

  testWidgets('ignora una carga de cuentas obsoleta tras cerrar sesión', (tester) async {
    final client = DeferredAccountsClient();
    final auth = FakeWalletAuthClient(token: 'token-a');
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: auth, choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('wallet-sign-in')));
    await tester.pump();
    expect(client.fetchedTokens, ['token-a']);
    await tester.tap(find.byKey(const Key('wallet-sign-out')));
    await tester.pump();
    client.pending.single.complete(const [WalletPaymentAccount(id: 'stale-account', currency: 'USD', balanceMinor: 100, availableBalanceMinor: 100)]);
    await tester.pump();
    expect(find.textContaining('stale-account'), findsNothing);
    expect(find.byKey(const Key('wallet-sign-in')), findsOneWidget);
  });

  testWidgets('conserva payload y clave tras resultado incierto seguido de 4xx', (tester) async {
    final client = FakeCholoKeyPaymentsClient(paymentErrors: [Exception('timeout'), const WalletHttpException(422, 'QR rechazado')]);
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: FakeWalletAuthClient(token: 'customer-token'), choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'cholokey.qr.v1.retry-after-4xx');
    await tester.enterText(find.byKey(const Key('qr-amount')), '2.50');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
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
    expect(find.textContaining('Reintenta con la misma clave'), findsOneWidget);
  });

  testWidgets('conserva UNKNOWN y ofrece reintento con la misma clave', (tester) async {
    final client = FakeCholoKeyPaymentsClient(paymentResult: const QrPaymentResult(transferId: '22222222-2222-4222-8222-222222222222', eventId: '33333333-3333-4333-8333-333333333333', state: 'UNKNOWN_PENDING_RECONCILIATION', amountMinor: 250, currency: 'USD'));
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: FakeWalletAuthClient(token: 'customer-token'), choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'cholokey.qr.v1.unknown');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    expect(find.text('Pago interbancario pendiente de conciliación'), findsOneWidget);
    expect(find.byKey(const Key('retry-qr-payment')), findsOneWidget);
    final firstKey = client.paymentCalls.single.idempotencyKey;
    await tester.tap(find.byKey(const Key('retry-qr-payment')));
    await tester.pumpAndSettle();
    expect(client.paymentCalls, hasLength(2));
    expect(client.paymentCalls[1].idempotencyKey, firstKey);
    expect(client.paymentCalls[1].payload, 'cholokey.qr.v1.unknown');
  });

  testWidgets('rechazo 4xx inicial permite iniciar una solicitud nueva', (tester) async {
    final client = FakeCholoKeyPaymentsClient(paymentErrors: [const WalletHttpException(422, 'QR rechazado')]);
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: FakeWalletAuthClient(token: 'customer-token'), choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'cholokey.qr.v1.initial-rejection');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();
    expect(find.text('Pagar QR'), findsOneWidget);
    expect(find.textContaining('QR rechazado'), findsOneWidget);
    expect(tester.widget<TextField>(find.byKey(const Key('qr-payload'))).readOnly, isFalse);
  });

  testWidgets('retry tras resultado incierto conserva payload y clave de idempotencia', (tester) async {
    final client = FakeCholoKeyPaymentsClient(paymentErrors: [Exception('timeout')]);
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: FakeWalletAuthClient(token: 'customer-token'), choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    await tester.enterText(find.byKey(const Key('qr-payload')), 'cholokey.qr.v1.retry-payload');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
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
    expect(find.text('Estado informado por el banco: PENDING'), findsOneWidget);
  });

  testWidgets('un 503 después del refresh conserva sesión y permite reintentar', (tester) async {
    final auth = FakeWalletAuthClient(token: 'old-token', refreshedToken: 'new-token');
    final client = FakeCholoKeyPaymentsClient(accountErrors: [
      const WalletHttpException(401, 'expired'),
      const WalletHttpException(503, 'unavailable'),
    ]);
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: auth, choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    expect(find.byKey(const Key('wallet-sign-out')), findsOneWidget);
    expect(find.text('No se pudieron cargar las cuentas. Inténtalo de nuevo.'), findsOneWidget);
    expect(find.text('La sesión venció. Inicia sesión de nuevo.'), findsNothing);
    expect(client.fetchedTokens, ['old-token', 'new-token']);
    await tester.tap(find.text('Reintentar carga de cuentas'));
    await tester.pumpAndSettle();
    expect(client.fetchedTokens.last, 'new-token');
    expect(find.byKey(const Key('wallet-sign-out')), findsOneWidget);
  });

  testWidgets('una cuenta desconectada después del refresh conserva la sesión', (tester) async {
    final auth = FakeWalletAuthClient(token: 'old-token', refreshedToken: 'new-token');
    final client = FakeCholoKeyPaymentsClient(accountErrors: [
      const WalletHttpException(401, 'expired'),
      Exception('connection lost'),
    ]);
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: auth, choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    expect(find.byKey(const Key('wallet-sign-out')), findsOneWidget);
    expect(find.text('No se pudieron cargar las cuentas. Inténtalo de nuevo.'), findsOneWidget);
    expect(find.text('La sesión venció. Inicia sesión de nuevo.'), findsNothing);
  });

  testWidgets('refresh rechazado muestra expiración en la pantalla de sign-in', (tester) async {
    final auth = FakeWalletAuthClient(token: 'old-token', refreshedToken: '');
    final client = FakeCholoKeyPaymentsClient(accountErrors: [const WalletHttpException(401, 'expired')]);
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: auth, choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    expect(find.byKey(const Key('wallet-sign-in')), findsOneWidget);
    expect(find.text('La sesión venció. Inicia sesión de nuevo.'), findsOneWidget);
    expect(find.byKey(const Key('wallet-sign-out')), findsNothing);
  });

  testWidgets('refresh completado tras logout no restaura la sesión', (tester) async {
    final refresh = Completer<String?>();
    final auth = FakeWalletAuthClient(token: 'old-token', pendingRefresh: refresh);
    final client = FakeCholoKeyPaymentsClient(accountErrors: [const WalletHttpException(401, 'expired')]);
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: auth, choloKeyPaymentsClient: client));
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

  testWidgets('renueva access token vencido para cargar cuentas sin pedir token', (tester) async {
    final auth = FakeWalletAuthClient(token: 'expired-access-token', refreshedToken: 'renewed-access-token');
    final client = FakeCholoKeyPaymentsClient(accountErrors: [const WalletHttpException(401, 'expired')]);
    await tester.pumpWidget(CholoPayWalletApp(walletAuthClient: auth, choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await signInWallet(tester);
    expect(auth.refreshCalls, 1);
    expect(client.fetchedTokens, ['expired-access-token', 'renewed-access-token']);
    expect(find.byKey(const Key('account-selector')), findsOneWidget);
  });
}
