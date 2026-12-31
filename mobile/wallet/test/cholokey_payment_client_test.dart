import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:cholopay_wallet/cholokey_payment_client.dart';
import 'package:cholopay_wallet/obligations_client.dart';

class FakePaymentTransport implements WalletHttpTransport {
  FakePaymentTransport(this.response);

  final WalletHttpResponse response;
  String? method;
  Uri? uri;
  Map<String, String>? headers;
  String? body;

  @override
  Future<WalletHttpResponse> send(
    String requestMethod,
    Uri requestUri, {
    Map<String, String> headers = const {},
    String? body,
  }) async {
    method = requestMethod;
    uri = requestUri;
    this.headers = headers;
    this.body = body;
    return response;
  }
}

void main() {
  test('fetches the bank-issued wallet session ID without decoding the bearer', () async {
    final transport = FakePaymentTransport(const WalletHttpResponse(
      200, '{"session_id":"opaque-session-1"}',
    ));
    final client = HttpCholoKeyPaymentsClient(
      baseUri: Uri.parse('https://wallet.example'), transport: transport,
    );
    expect(await client.fetchWalletSessionId(customerToken: 'opaque-access-token'), 'opaque-session-1');
    expect(transport.method, 'GET');
    expect(transport.uri!.path, '/api/v1/wallet/session');
    expect(transport.headers!['Authorization'], 'Bearer opaque-access-token');
  });

  test('rejects invalid wallet session response', () async {
    final transport = FakePaymentTransport(const WalletHttpResponse(200, '{"session_id":" "}'));
    final client = HttpCholoKeyPaymentsClient(
      baseUri: Uri.parse('https://wallet.example'), transport: transport,
    );
    await expectLater(client.fetchWalletSessionId(customerToken: 'token'), throwsFormatException);
  });

  test('loads only the authenticated customer accounts through the same-origin API proxy', () async {
    final transport = FakePaymentTransport(WalletHttpResponse(200, jsonEncode({
      'accounts': [
        {
          'account_id': '11111111-1111-4111-8111-111111111111',
          'currency': 'USD',
          'balance_minor': 1200,
          'available_balance_minor': 1100,
        },
      ],
    })));
    final client = HttpCholoKeyPaymentsClient(
      baseUri: Uri.parse('http://127.0.0.1:3001'),
      transport: transport,
    );

    final accounts = await client.fetchAccounts(customerToken: 'customer-token');

    expect(transport.method, 'GET');
    expect(transport.uri!.path, '/api/v1/wallet/accounts');
    expect(transport.headers!['Authorization'], 'Bearer customer-token');
    expect(accounts.single.id, '11111111-1111-4111-8111-111111111111');
    expect(accounts.single.availableBalanceMinor, 1100);
  });

  test('requests an authoritative QR preview with the OIDC customer bearer', () async {
    final transport = FakePaymentTransport(WalletHttpResponse(200, jsonEncode({
      'ownerParticipantId': 'owner-1',
      'qrKeyId': 'key-1',
      'payloadHash': 'a' * 64,
      'owner': 'Banco Costa',
      'recipient': '•••• 1234',
      'kind': 'DYNAMIC',
      'amountMinor': 250,
      'currency': 'USD',
      'reference': 'pedido-1',
    })));
    final client = HttpCholoKeyPaymentsClient(
      baseUri: Uri.parse('http://127.0.0.1:3001'),
      transport: transport,
    );

    final preview = await client.previewQr(
      customerToken: 'oidc-access-token',
      payload: 'qr-payload',
    );

    expect(transport.method, 'POST');
    expect(transport.uri!.path, '/api/v1/wallet/qr/payment-previews');
    expect(transport.headers!['Authorization'], 'Bearer oidc-access-token');
    expect(jsonDecode(transport.body!)['payload'], 'qr-payload');
    expect(preview.recipient, '•••• 1234');
    expect(preview.owner, 'Banco Costa');
    expect(preview.kind, 'DYNAMIC');
    expect(preview.amountMinor, 250);
    expect(preview.currency, 'USD');
  });

  test('blocks QR previews without a verified supported currency or fixed dynamic amount', () {
    final base = {
      'ownerParticipantId': 'owner-1',
      'qrKeyId': 'key-1',
      'payloadHash': 'a' * 64,
      'owner': 'Banco Costa',
      'recipient': '•••• 1234',
      'kind': 'DYNAMIC',
      'amountMinor': 250,
      'currency': 'EUR',
    };
    expect(() => QrPaymentPreview.fromJson(base), throwsFormatException);
    expect(
      () => QrPaymentPreview.fromJson({...base, 'currency': 'USD', 'amountMinor': null}),
      throwsFormatException,
    );
  });

  test('submits QR payment with the same customer bearer and stable idempotency key', () async {
    final transport = FakePaymentTransport(WalletHttpResponse(202, jsonEncode({
      'transfer_id': '22222222-2222-4222-8222-222222222222',
      'event_id': '33333333-3333-4333-8333-333333333333',
      'state': 'PENDING',
      'amount_minor': 250,
      'currency': 'USD',
      'reference': 'pedido-1',
    })));
    final client = HttpCholoKeyPaymentsClient(
      baseUri: Uri.parse('http://127.0.0.1:3001'),
      transport: transport,
    );

    final result = await client.payQr(
      customerToken: 'customer-token',
      sourceAccountId: '11111111-1111-4111-8111-111111111111',
      payload: 'cholokey.qr.v1.dynamic-payload',
      idempotencyKey: 'wallet-qr-stable-1',
      amountMinor: 250,
    );

    expect(transport.method, 'POST');
    expect(transport.uri!.path, '/api/v1/wallet/qr/payments');
    expect(transport.headers!['Authorization'], 'Bearer customer-token');
    expect(transport.headers!['Idempotency-Key'], 'wallet-qr-stable-1');
    final body = jsonDecode(transport.body!) as Map<String, dynamic>;
    expect(body['source_account_id'], '11111111-1111-4111-8111-111111111111');
    expect(body['payload'], 'cholokey.qr.v1.dynamic-payload');
    expect(body['amount_minor'], 250);
    expect(result.state, 'PENDING');
    expect(result.transferId, '22222222-2222-4222-8222-222222222222');
    expect(result.reference, 'pedido-1');
  });

  test('accepts local completion with journal evidence and no interbank event', () {
    final result = QrPaymentResult.fromJson({
      'transfer_id': '22222222-2222-4222-8222-222222222222',
      'state': 'COMPLETED',
      'journal_id': '44444444-4444-4444-8444-444444444444',
      'amount_minor': 250,
      'currency': 'USD',
    });

    expect(result.isLocalCompleted, isTrue);
    expect(result.isCompleted, isTrue);
    expect(result.eventId, isNull);
  });

  test('does not classify interbank completion with an event as local', () {
    final result = QrPaymentResult.fromJson({
      'transfer_id': '22222222-2222-4222-8222-222222222222',
      'event_id': '33333333-3333-4333-8333-333333333333',
      'state': 'COMPLETED',
      'journal_id': '44444444-4444-4444-8444-444444444444',
      'amount_minor': 250,
      'currency': 'USD',
    });

    expect(result.isLocalCompleted, isFalse);
    expect(result.isCompleted, isTrue);
  });

  test('rejects a completed response without local journal evidence', () async {
    final transport = FakePaymentTransport(WalletHttpResponse(200, jsonEncode({
      'transfer_id': '22222222-2222-4222-8222-222222222222',
      'event_id': '33333333-3333-4333-8333-333333333333',
      'state': 'COMPLETED',
      'amount_minor': 250,
      'currency': 'USD',
    })));
    final client = HttpCholoKeyPaymentsClient(
      baseUri: Uri.parse('http://127.0.0.1:3001'),
      transport: transport,
    );

    await expectLater(
      client.payQr(
        customerToken: 'customer-token',
        sourceAccountId: '11111111-1111-4111-8111-111111111111',
        payload: 'cholokey.qr.v1.payload',
        idempotencyKey: 'wallet-qr-1',
        amountMinor: 250,
      ),
      throwsFormatException,
    );
  });

  test('rejects a nonpositive supplied amount before making the request', () async {
    final transport = FakePaymentTransport(WalletHttpResponse(202, jsonEncode({
      'transfer_id': 'transfer-1',
      'event_id': 'event-1',
      'state': 'PENDING',
      'amount_minor': 250,
      'currency': 'USD',
    })));
    final client = HttpCholoKeyPaymentsClient(
      baseUri: Uri.parse('http://127.0.0.1:3001'),
      transport: transport,
    );

    await expectLater(
      client.payQr(
        customerToken: 'customer-token',
        sourceAccountId: '11111111-1111-4111-8111-111111111111',
        payload: 'cholokey.qr.v1.payload',
        idempotencyKey: 'wallet-qr-amount',
        amountMinor: 0,
      ),
      throwsArgumentError,
    );
    expect(transport.method, isNull);
  });

  test('validates amount and currency in a pending response', () {
    expect(
      () => QrPaymentResult.fromJson({
        'transfer_id': 'transfer-1',
        'event_id': 'event-1',
        'state': 'PENDING',
        'amount_minor': 0,
        'currency': 'USD',
      }),
      throwsFormatException,
    );
    expect(
      () => QrPaymentResult.fromJson({
        'transfer_id': 'transfer-1',
        'event_id': 'event-1',
        'state': 'PENDING',
        'amount_minor': 250,
        'currency': 'EUR',
      }),
      throwsFormatException,
    );
  });

  test('rejects an empty customer token and preserves HTTP failures', () async {
    final transport = FakePaymentTransport(const WalletHttpResponse(503, 'proxy unavailable'));
    final client = HttpCholoKeyPaymentsClient(
      baseUri: Uri.parse('http://127.0.0.1:3001'),
      transport: transport,
    );

    expect(
      () => client.fetchAccounts(customerToken: ''),
      throwsArgumentError,
    );
    expect(
      () => client.fetchAccounts(customerToken: 'customer-token'),
      throwsA(isA<WalletHttpException>()),
    );
  });
}
