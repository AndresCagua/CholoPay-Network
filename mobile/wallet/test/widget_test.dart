import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:cholopay_wallet/cholokey_payment_client.dart';
import 'package:cholopay_wallet/main.dart';
import 'package:cholopay_wallet/obligations_client.dart';

class FakeCholoKeyPaymentsClient implements CholoKeyPaymentsClient {
  FakeCholoKeyPaymentsClient({this.paymentErrors = const [], this.paymentResult});

  final List<Exception> paymentErrors;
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

void main() {
  testWidgets('muestra obligaciones sintéticas participant-scoped y simula su pago', (
    WidgetTester tester,
  ) async {
    await tester.pumpWidget(const CholoPayWalletApp(
      obligationsClient: SyntheticObligationsClient(obligations: syntheticObligations),
    ));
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

  testWidgets('muestra error explícito al fallar la consulta de obligaciones', (
    WidgetTester tester,
  ) async {
    await tester.pumpWidget(CholoPayWalletApp(
      obligationsClient: SyntheticObligationsClient(failure: Exception('gateway caído')),
    ));
    await tester.pumpAndSettle();
    await tester.drag(find.byType(ListView), const Offset(0, -550));
    await tester.pumpAndSettle();

    expect(find.text('No se pudieron consultar las obligaciones'), findsOneWidget);
    expect(find.text('gateway caído'), findsOneWidget);
  });

  testWidgets('muestra estado vacío explícito sin inventar obligaciones', (
    WidgetTester tester,
  ) async {
    await tester.pumpWidget(const CholoPayWalletApp(
      obligationsClient: SyntheticObligationsClient(obligations: <Obligation>[]),
    ));
    await tester.pumpAndSettle();
    await tester.drag(find.byType(ListView), const Offset(0, -550));
    await tester.pumpAndSettle();

    expect(find.text('No hay obligaciones abiertas'), findsOneWidget);
    expect(find.text('Luz sintética'), findsNothing);
  });

  testWidgets('no habilita pagos reales sin configurar el proxy de API', (
    WidgetTester tester,
  ) async {
    await tester.pumpWidget(const CholoPayWalletApp());
    await tester.pumpAndSettle();

    expect(find.text('Pago CholoKey/QR'), findsOneWidget);
    expect(find.textContaining('API sin configurar'), findsOneWidget);
    expect(tester.widget<FilledButton>(find.byKey(const Key('submit-qr-payment'))).onPressed, isNull);
  });

  testWidgets('carga cuentas del token de cliente y selecciona una cuenta propia', (
    WidgetTester tester,
  ) async {
    final client = FakeCholoKeyPaymentsClient();
    await tester.pumpWidget(CholoPayWalletApp(choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('customer-token')), 'customer-token');
    await tester.tap(find.byKey(const Key('load-customer-accounts')));
    await tester.pumpAndSettle();

    expect(client.fetchedTokens, ['customer-token']);
    expect(find.byKey(const Key('account-selector')), findsOneWidget);
    expect(find.textContaining('11111111-1111-4111-8111-111111111111'), findsOneWidget);
  });

  testWidgets('envía QR con cuenta/token de cliente y muestra el estado PENDING real', (
    WidgetTester tester,
  ) async {
    final client = FakeCholoKeyPaymentsClient();
    await tester.pumpWidget(CholoPayWalletApp(choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('customer-token')), 'customer-token');
    await tester.tap(find.byKey(const Key('load-customer-accounts')));
    await tester.pumpAndSettle();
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
    expect(find.text('El pago interbancario sigue pendiente. Esta respuesta HTTP no confirma liquidación.'), findsOneWidget);
    expect(find.text('Transferencia: 22222222-2222-4222-8222-222222222222'), findsOneWidget);
  });

  testWidgets('muestra rechazo sin presentarlo como pendiente', (WidgetTester tester) async {
    final client = FakeCholoKeyPaymentsClient(
      paymentResult: const QrPaymentResult(
        transferId: '22222222-2222-4222-8222-222222222222',
        eventId: '33333333-3333-4333-8333-333333333333',
        state: 'REJECTED',
        amountMinor: 250,
        currency: 'USD',
      ),
    );
    await tester.pumpWidget(CholoPayWalletApp(choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('customer-token')), 'customer-token');
    await tester.tap(find.byKey(const Key('load-customer-accounts')));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('qr-payload')), 'cholokey.qr.v1.rejected');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();

    expect(find.text('Pago rechazado'), findsOneWidget);
    expect(find.text('El banco rechazó el pago. Puedes iniciar una nueva solicitud.'), findsOneWidget);
    expect(find.text('Pago interbancario pendiente'), findsNothing);
  });

  testWidgets('ignora respuesta de cuentas obsoleta tras cambiar el token', (
    WidgetTester tester,
  ) async {
    final client = DeferredAccountsClient();
    await tester.pumpWidget(CholoPayWalletApp(choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('customer-token')), 'token-a');
    await tester.tap(find.byKey(const Key('load-customer-accounts')));
    await tester.pump();
    await tester.enterText(find.byKey(const Key('customer-token')), 'token-b');
    client.pending[0].complete(const [WalletPaymentAccount(
      id: 'stale-account', currency: 'USD', balanceMinor: 100, availableBalanceMinor: 100,
    )]);
    await tester.pump();

    expect(find.textContaining('stale-account'), findsNothing);
    await tester.tap(find.byKey(const Key('load-customer-accounts')));
    await tester.pump();
    expect(client.fetchedTokens, ['token-a', 'token-b']);
    client.pending[1].complete(const [WalletPaymentAccount(
      id: 'current-account', currency: 'USD', balanceMinor: 200, availableBalanceMinor: 200,
    )]);
    await tester.pumpAndSettle();
    expect(find.textContaining('current-account'), findsOneWidget);
  });

  testWidgets('ignora error de cuentas obsoleto tras cambiar el token', (
    WidgetTester tester,
  ) async {
    final client = DeferredAccountsClient();
    await tester.pumpWidget(CholoPayWalletApp(choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('customer-token')), 'token-a');
    await tester.tap(find.byKey(const Key('load-customer-accounts')));
    await tester.pump();
    await tester.enterText(find.byKey(const Key('customer-token')), 'token-b');
    client.pending[0].completeError(Exception('stale failure'));
    await tester.pump();

    expect(find.byKey(const Key('accounts-error')), findsNothing);
    await tester.tap(find.byKey(const Key('load-customer-accounts')));
    await tester.pump();
    client.pending[1].complete(const [WalletPaymentAccount(
      id: 'current-account', currency: 'USD', balanceMinor: 200, availableBalanceMinor: 200,
    )]);
    await tester.pumpAndSettle();
    expect(find.textContaining('current-account'), findsOneWidget);
  });

  testWidgets('conserva payload y clave tras resultado incierto seguido de 4xx', (
    WidgetTester tester,
  ) async {
    final client = FakeCholoKeyPaymentsClient(paymentErrors: [
      Exception('timeout'),
      const WalletHttpException(422, 'QR rechazado'),
    ]);
    await tester.pumpWidget(CholoPayWalletApp(choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('customer-token')), 'customer-token');
    await tester.tap(find.byKey(const Key('load-customer-accounts')));
    await tester.pumpAndSettle();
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
    expect(
      find.textContaining('no cambies los datos ni inicies otro pago'),
      findsOneWidget,
    );
  });

  testWidgets('conserva UNKNOWN y ofrece reintento con la misma clave', (
    WidgetTester tester,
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
    await tester.pumpWidget(CholoPayWalletApp(choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('customer-token')), 'customer-token');
    await tester.tap(find.byKey(const Key('load-customer-accounts')));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('qr-payload')), 'cholokey.qr.v1.unknown');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();

    expect(find.text('Pago interbancario pendiente de conciliación'), findsOneWidget);
    expect(find.byKey(const Key('retry-qr-payment')), findsOneWidget);
    expect(find.byKey(const Key('new-qr-payment')), findsNothing);
    final firstKey = client.paymentCalls.single.idempotencyKey;

    await tester.tap(find.byKey(const Key('retry-qr-payment')));
    await tester.pumpAndSettle();

    expect(client.paymentCalls, hasLength(2));
    expect(client.paymentCalls[1].idempotencyKey, firstKey);
    expect(client.paymentCalls[1].payload, 'cholokey.qr.v1.unknown');
  });

  testWidgets('rechazo 4xx inicial permite iniciar una solicitud nueva', (
    WidgetTester tester,
  ) async {
    final client = FakeCholoKeyPaymentsClient(
      paymentErrors: [const WalletHttpException(422, 'QR rechazado')],
    );
    await tester.pumpWidget(CholoPayWalletApp(choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('customer-token')), 'customer-token');
    await tester.tap(find.byKey(const Key('load-customer-accounts')));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('qr-payload')), 'cholokey.qr.v1.initial-rejection');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();

    expect(find.text('Pagar QR'), findsOneWidget);
    expect(find.textContaining('QR rechazado'), findsOneWidget);
    expect(tester.widget<TextField>(find.byKey(const Key('qr-payload'))).readOnly, isFalse);
  });

  testWidgets('retry tras resultado incierto conserva payload y clave de idempotencia', (
    WidgetTester tester,
  ) async {
    final client = FakeCholoKeyPaymentsClient(paymentErrors: [Exception('timeout')]);
    await tester.pumpWidget(CholoPayWalletApp(choloKeyPaymentsClient: client));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('customer-token')), 'customer-token');
    await tester.tap(find.byKey(const Key('load-customer-accounts')));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('qr-payload')), 'cholokey.qr.v1.retry-payload');
    await tester.drag(find.byType(ListView), const Offset(0, -350));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('submit-qr-payment')));
    await tester.pumpAndSettle();

    expect(find.textContaining('Reintenta con la misma clave'), findsOneWidget);
    expect(find.text('Reintentar con la misma clave'), findsOneWidget);
    expect(client.paymentCalls, hasLength(1));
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
}
