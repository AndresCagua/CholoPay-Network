import 'dart:convert';
import 'dart:developer' as developer;

import 'obligations_client.dart';

const _logHttpBodies = bool.fromEnvironment(
  'CHOLONET_WALLET_LOG_HTTP_BODIES',
  defaultValue: false,
);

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

class QrPaymentPreview {
  const QrPaymentPreview({
    required this.ownerParticipantId,
    required this.qrKeyId,
    required this.payloadHash,
    required this.owner,
    required this.recipient,
    required this.kind,
    this.amountMinor,
    this.currency,
    this.reference,
  });

  final String ownerParticipantId;
  final String qrKeyId;
  final String payloadHash;
  final String owner;
  final String recipient;
  final String kind;
  final int? amountMinor;
  final String? currency;
  final String? reference;

  factory QrPaymentPreview.fromJson(Map<String, dynamic> json) {
    String requiredString(String key) {
      final value = json[key];
      if (value is! String || value.trim().isEmpty) {
        throw FormatException('La vista previa no incluye $key válido.');
      }
      return value;
    }

    final kind = requiredString('kind');
    if (kind != 'STATIC' && kind != 'DYNAMIC') {
      throw const FormatException('La vista previa incluye un tipo QR inválido.');
    }
    final payloadHash = requiredString('payloadHash');
    if (!RegExp(r'^[0-9a-f]{64}$').hasMatch(payloadHash)) {
      throw const FormatException('La vista previa incluye una huella QR inválida.');
    }
    final amount = json['amountMinor'];
    final currency = json['currency'];
    if ((amount != null && (amount is! int || amount <= 0)) ||
        (currency != null && (currency is! String || currency.trim().isEmpty))) {
      throw const FormatException('La vista previa incluye importe o moneda inválidos.');
    }
    if (amount != null && currency == null) {
      throw const FormatException('La vista previa no verifica la moneda del importe.');
    }
    if (currency != null && currency != 'USD') {
      throw const FormatException('La moneda de la vista previa no está soportada.');
    }
    if (kind == 'DYNAMIC' && (amount == null || currency == null)) {
      throw const FormatException('El QR dinámico no incluye importe y moneda verificados.');
    }
    final reference = json['reference'];
    if (reference != null && (reference is! String || reference.trim().isEmpty)) {
      throw const FormatException('La vista previa incluye una referencia inválida.');
    }
    return QrPaymentPreview(
      ownerParticipantId: requiredString('ownerParticipantId'),
      qrKeyId: requiredString('qrKeyId'),
      payloadHash: payloadHash,
      owner: requiredString('owner'),
      recipient: requiredString('recipient'),
      kind: kind,
      amountMinor: amount as int?,
      currency: currency as String?,
      reference: reference as String?,
    );
  }
}

class QrPaymentResult {
  const QrPaymentResult({
    required this.transferId,
    required this.eventId,
    required this.state,
    required this.amountMinor,
    required this.currency,
    this.journalId,
    this.reference,
  });

  final String transferId;
  final String? eventId;
  final String state;
  final int amountMinor;
  final String currency;
  final String? journalId;
  final String? reference;

  bool get isLocalCompleted =>
      state == 'COMPLETED' && journalId != null && eventId == null;
  bool get isCompleted => state == 'COMPLETED' && journalId != null;
  bool get isInterbankPending => state == 'PENDING';
  bool get isUnknownPendingReconciliation =>
      state == 'UNKNOWN_PENDING_RECONCILIATION';
  bool get isRejected => state == 'REJECTED';

  factory QrPaymentResult.fromJson(Map<String, dynamic> json) {
    String requiredString(String key) {
      final value = json[key];
      if (value is! String || value.trim().isEmpty) {
        throw FormatException('La respuesta QR no incluye $key válido.');
      }
      return value;
    }

    final state = requiredString('state');
    const validStates = {
      'CREATED',
      'VALIDATING',
      'FUNDS_RESERVED',
      'READY_FOR_SETTLEMENT',
      'SETTLED',
      'CREDIT_PENDING',
      'COMPLETED',
      'REJECTED',
      'UNKNOWN_PENDING_RECONCILIATION',
      'PENDING',
    };
    if (!validStates.contains(state)) {
      throw const FormatException(
          'La respuesta QR incluye un estado desconocido.');
    }
    final amount = json['amount_minor'];
    if (amount is! int || amount <= 0) {
      throw const FormatException(
          'La respuesta QR incluye un importe inválido.');
    }
    final currency = requiredString('currency');
    if (currency != 'USD') {
      throw const FormatException(
          'La respuesta QR incluye una moneda no soportada.');
    }
    final journal = json['journal_id'];
    if (journal != null && (journal is! String || journal.trim().isEmpty)) {
      throw const FormatException(
          'La respuesta QR incluye un journal inválido.');
    }
    if (state == 'COMPLETED' && journal == null) {
      throw const FormatException(
          'Un pago local completado debe incluir evidencia de journal.');
    }
    final event = json['event_id'];
    if (event != null && (event is! String || event.trim().isEmpty)) {
      throw const FormatException(
          'La respuesta QR incluye un event_id inválido.');
    }
    final reference = json['reference'];
    if (reference != null &&
        (reference is! String || reference.trim().isEmpty)) {
      throw const FormatException(
          'La respuesta QR incluye una referencia inválida.');
    }
    return QrPaymentResult(
      transferId: requiredString('transfer_id'),
      eventId: event as String?,
      state: state,
      amountMinor: amount,
      currency: currency,
      journalId: journal as String?,
      reference: reference as String?,
    );
  }
}

abstract interface class CholoKeyPaymentsClient {
  Future<String> fetchWalletSessionId({required String customerToken});

  Future<List<WalletPaymentAccount>> fetchAccounts({
    required String customerToken,
  });

  Future<QrPaymentPreview> previewQr({
    required String customerToken,
    required String payload,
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
      throw ArgumentError.value(
          customerToken, 'customerToken', 'must not be empty');
    }
    final headers = <String, String>{'Authorization': 'Bearer $token'};
    if (idempotencyKey != null) headers['Idempotency-Key'] = idempotencyKey;
    final requestTimer = Stopwatch()..start();
    final correlation =
        idempotencyKey == null ? '' : ' idempotencyKey=$idempotencyKey';
    developer.log(
      'event=request_started method=$method path=${uri.path}$correlation',
      name: 'CholoPayWallet.http',
    );
    if (_logHttpBodies && body != null) {
      developer.log(
        'event=request_body method=$method path=${uri.path}$correlation body=$body',
        name: 'CholoPayWallet.http',
      );
    }

    late final WalletHttpResponse response;
    try {
      response =
          await _transport.send(method, uri, headers: headers, body: body);
    } catch (error, stackTrace) {
      requestTimer.stop();
      developer.log(
        'event=transport_error method=$method path=${uri.path}$correlation '
        'errorType=${error.runtimeType} error=$error '
        'durationMs=${requestTimer.elapsedMilliseconds}',
        name: 'CholoPayWallet.http',
        error: error,
        stackTrace: stackTrace,
      );
      rethrow;
    }
    requestTimer.stop();
    developer.log(
      'event=response_received method=$method path=${uri.path}$correlation '
      'status=${response.statusCode} responseBytes=${utf8.encode(response.body).length} '
      'durationMs=${requestTimer.elapsedMilliseconds}',
      name: 'CholoPayWallet.http',
    );
    if (_logHttpBodies) {
      developer.log(
        'event=response_body method=$method path=${uri.path}$correlation '
        'body=${response.body}',
        name: 'CholoPayWallet.http',
      );
    }
    if (response.statusCode < 200 || response.statusCode >= 300) {
      developer.log(
        'event=http_error method=$method path=${uri.path}$correlation '
        'status=${response.statusCode}',
        name: 'CholoPayWallet.http',
      );
      throw WalletHttpException(response.statusCode, response.body);
    }
    try {
      return jsonDecode(response.body) as Map<String, dynamic>;
    } catch (error, stackTrace) {
      developer.log(
        'event=response_decode_error method=$method path=${uri.path}$correlation '
        'errorType=${error.runtimeType}',
        name: 'CholoPayWallet.http',
        stackTrace: stackTrace,
      );
      rethrow;
    }
  }

  @override
  Future<String> fetchWalletSessionId({required String customerToken}) async {
    final json = await _request(
      'GET',
      _uri('/v1/wallet/session'),
      customerToken: customerToken,
    );
    final sessionId = json['session_id'];
    if (sessionId is! String || sessionId.trim().isEmpty) {
      throw const FormatException('La sesión del banco no incluye un identificador válido.');
    }
    return sessionId;
  }

  @override
  Future<List<WalletPaymentAccount>> fetchAccounts({
    required String customerToken,
  }) async {
    final json = await _request(
      'GET',
      _uri('/v1/wallet/accounts'),
      customerToken: customerToken,
    );
    return (json['accounts'] as List<dynamic>)
        .map((account) =>
            WalletPaymentAccount.fromJson(account as Map<String, dynamic>))
        .toList(growable: false);
  }

  @override
  Future<QrPaymentPreview> previewQr({
    required String customerToken,
    required String payload,
  }) async {
    if (payload.trim().isEmpty) {
      throw ArgumentError.value(payload, 'payload', 'must not be empty');
    }
    final json = await _request(
      'POST',
      _uri('/v1/wallet/qr/payment-previews'),
      customerToken: customerToken,
      body: jsonEncode({'payload': payload}),
    );
    return QrPaymentPreview.fromJson(json);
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
      throw ArgumentError.value(
          idempotencyKey, 'idempotencyKey', 'must not be empty');
    }
    if (amountMinor != null && amountMinor <= 0) {
      throw ArgumentError.value(
          amountMinor, 'amountMinor', 'must be greater than zero');
    }
    final request = <String, dynamic>{
      'source_account_id': sourceAccountId,
      'payload': payload,
      if (amountMinor != null) 'amount_minor': amountMinor,
    };
    final json = await _request(
      'POST',
      _uri('/v1/wallet/qr/payments'),
      customerToken: customerToken,
      idempotencyKey: idempotencyKey,
      body: jsonEncode(request),
    );
    return QrPaymentResult.fromJson(json);
  }
}
