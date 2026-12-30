import 'dart:convert';

import 'package:flutter_secure_storage/flutter_secure_storage.dart';

class WalletPaymentAttempt {
  const WalletPaymentAttempt({
    required this.sourceAccountId,
    required this.payload,
    required this.idempotencyKey,
    this.amountMinor,
  });

  final String sourceAccountId;
  final String payload;
  final String idempotencyKey;
  final int? amountMinor;

  Map<String, dynamic> toJson() => {
        'sourceAccountId': sourceAccountId,
        'payload': payload,
        'idempotencyKey': idempotencyKey,
        if (amountMinor != null) 'amountMinor': amountMinor,
      };

  factory WalletPaymentAttempt.fromJson(Map<String, dynamic> json) {
    final account = json['sourceAccountId'];
    final payload = json['payload'];
    final key = json['idempotencyKey'];
    final amount = json['amountMinor'];
    if (account is! String || account.isEmpty || payload is! String ||
        payload.isEmpty || key is! String || key.isEmpty ||
        (amount != null && (amount is! int || amount <= 0))) {
      throw const FormatException('El intento de pago guardado no es válido.');
    }
    return WalletPaymentAttempt(
      sourceAccountId: account,
      payload: payload,
      idempotencyKey: key,
      amountMinor: amount as int?,
    );
  }
}

abstract interface class WalletPaymentAttemptStore {
  Future<WalletPaymentAttempt?> load(String sessionId);
  Future<void> save(String sessionId, WalletPaymentAttempt attempt);
  Future<void> clear(String sessionId);
}

class SecureWalletPaymentAttemptStore implements WalletPaymentAttemptStore {
  SecureWalletPaymentAttemptStore({FlutterSecureStorage? storage})
      : _storage = storage ?? const FlutterSecureStorage();

  final FlutterSecureStorage _storage;
  String _key(String sessionId) =>
      'wallet.qr.attempt.${base64Url.encode(utf8.encode(sessionId)).replaceAll('=', '')}';

  @override
  Future<WalletPaymentAttempt?> load(String sessionId) async {
    final value = await _storage.read(key: _key(sessionId));
    if (value == null) return null;
    return WalletPaymentAttempt.fromJson(jsonDecode(value) as Map<String, dynamic>);
  }

  @override
  Future<void> save(String sessionId, WalletPaymentAttempt attempt) =>
      _storage.write(key: _key(sessionId), value: jsonEncode(attempt.toJson()));

  @override
  Future<void> clear(String sessionId) => _storage.delete(key: _key(sessionId));
}
