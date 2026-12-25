import 'dart:convert';

import 'obligations_client.dart';

class WalletPaymentAccount {
  const WalletPaymentAccount({
    required this.id,
    required this.currency,
    required this.balanceMinor,
    required this.availableBalanceMinor,
  });

  final String id;
  final String currency;
  final int balanceMinor;
  final int availableBalanceMinor;

  factory WalletPaymentAccount.fromJson(Map<String, dynamic> json) =>
      WalletPaymentAccount(
        id: json['account_id'] as String,
        currency: json['currency'] as String,
        balanceMinor: json['balance_minor'] as int,
        availableBalanceMinor: json['available_balance_minor'] as int,
      );
}

class QrPaymentResult {
  const QrPaymentResult({
    required this.transferId,
    required this.eventId,
    required this.state,
    required this.amountMinor,
    required this.currency,
    this.reference,
  });

  final String transferId;
  final String eventId;
  final String state;
  final int amountMinor;
  final String currency;
  final String? reference;

  factory QrPaymentResult.fromJson(Map<String, dynamic> json) => QrPaymentResult(
        transferId: json['transfer_id'] as String,
        eventId: json['event_id'] as String,
        state: json['state'] as String,
        amountMinor: json['amount_minor'] as int,
        currency: json['currency'] as String,
        reference: json['reference'] as String?,
      );
}

abstract interface class CholoKeyPaymentsClient {
  Future<List<WalletPaymentAccount>> fetchAccounts({
    required String customerToken,
  });

  Future<QrPaymentResult> payQr({
    required String customerToken,
    required String sourceAccountId,
    required String payload,
    int? amountMinor,
    required String idempotencyKey,
  });
}

class HttpCholoKeyPaymentsClient implements CholoKeyPaymentsClient {
  HttpCholoKeyPaymentsClient({
    required Uri baseUri,
    WalletHttpTransport? transport,
  })  : _baseUri = baseUri,
        _transport = transport ?? DartIoWalletHttpTransport();

  final Uri _baseUri;
  final WalletHttpTransport _transport;

  Uri _uri(String path) => _baseUri.resolve('/api$path');

  Future<Map<String, dynamic>> _request(
    String method,
    Uri uri, {
    required String customerToken,
    String? idempotencyKey,
    String? body,
  }) async {
    final token = customerToken.trim();
    if (token.isEmpty) {
      throw ArgumentError.value(customerToken, 'customerToken', 'must not be empty');
    }
    final headers = <String, String>{'Authorization': 'Bearer $token'};
    if (idempotencyKey != null) headers['Idempotency-Key'] = idempotencyKey;
    final response = await _transport.send(method, uri, headers: headers, body: body);
    if (response.statusCode < 200 || response.statusCode >= 300) {
      throw WalletHttpException(response.statusCode, response.body);
    }
    return jsonDecode(response.body) as Map<String, dynamic>;
  }

  @override
  Future<List<WalletPaymentAccount>> fetchAccounts({
    required String customerToken,
  }) async {
    final json = await _request(
      'GET',
      _uri('/v1/accounts'),
      customerToken: customerToken,
    );
    return (json['accounts'] as List<dynamic>)
        .map((account) => WalletPaymentAccount.fromJson(account as Map<String, dynamic>))
        .toList(growable: false);
  }

  @override
  Future<QrPaymentResult> payQr({
    required String customerToken,
    required String sourceAccountId,
    required String payload,
    int? amountMinor,
    required String idempotencyKey,
  }) async {
    if (idempotencyKey.trim().isEmpty) {
      throw ArgumentError.value(idempotencyKey, 'idempotencyKey', 'must not be empty');
    }
    final request = <String, dynamic>{
      'source_account_id': sourceAccountId,
      'payload': payload,
      if (amountMinor != null) 'amount_minor': amountMinor,
    };
    final json = await _request(
      'POST',
      _uri('/v1/qr/payments'),
      customerToken: customerToken,
      idempotencyKey: idempotencyKey,
      body: jsonEncode(request),
    );
    return QrPaymentResult.fromJson(json);
  }
}
