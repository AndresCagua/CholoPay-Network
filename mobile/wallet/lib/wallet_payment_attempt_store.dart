import 'dart:convert';

import 'package:flutter/services.dart';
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

abstract interface class LegacyPaymentAttemptStorage {
  Future<String?> read(String key);
  Future<void> delete(String key);
}

class _FlutterSecureLegacyStorage implements LegacyPaymentAttemptStorage {
  _FlutterSecureLegacyStorage(this.storage);
  final FlutterSecureStorage storage;

  @override
  Future<String?> read(String key) => storage.read(key: key);

  @override
  Future<void> delete(String key) => storage.delete(key: key);
}

/// Android durable encrypted storage. Other platforms retain the plugin store.
class SecureWalletPaymentAttemptStore implements WalletPaymentAttemptStore {
  SecureWalletPaymentAttemptStore({
    LegacyPaymentAttemptStorage? legacyStorage,
    MethodChannel? channel,
  })  : _legacy = legacyStorage ??
            _FlutterSecureLegacyStorage(const FlutterSecureStorage()),
        _channel = channel ?? const MethodChannel('cholopay/wallet_attempts');

  final LegacyPaymentAttemptStorage _legacy;
  final MethodChannel _channel;

  String _key(String sessionId) =>
      'wallet.qr.attempt.${base64Url.encode(utf8.encode(sessionId)).replaceAll('=', '')}';

  Future<T> _native<T>(String method, String key, [String? value]) async {
    final result = await _channel.invokeMethod<T>(method, {
      'key': key,
      if (value != null) 'value': value,
    });
    return result as T;
  }

  @override
  Future<WalletPaymentAttempt?> load(String sessionId) async {
    final key = _key(sessionId);
    final value = await _native<String?>('read', key);
    if (value != null) {
      return WalletPaymentAttempt.fromJson(
        jsonDecode(value) as Map<String, dynamic>,
      );
    }
    // Only a positively observed new-store absence permits legacy fallback.
    final legacy = await _legacy.read(key);
    if (legacy == null) return null;
    final attempt = WalletPaymentAttempt.fromJson(
      jsonDecode(legacy) as Map<String, dynamic>,
    );
    final migrated = await _native<bool>('write', key, legacy);
    if (!migrated) throw StateError('No se pudo migrar el intento guardado.');
    await _legacy.delete(key);
    return attempt;
  }

  @override
  Future<void> save(String sessionId, WalletPaymentAttempt attempt) async {
    final ok = await _native<bool>(
      'write',
      _key(sessionId),
      jsonEncode(attempt.toJson()),
    );
    if (!ok) throw StateError('No se pudo guardar durablemente el intento.');
  }

  @override
  Future<void> clear(String sessionId) async {
    final key = _key(sessionId);
    // Retire legacy first: if its deletion fails after taking effect, the
    // durable record remains authoritative and cannot be resurrected/lost.
    await _legacy.delete(key);
    final ok = await _native<bool>('delete', key);
    if (!ok) throw StateError('No se pudo eliminar el intento guardado.');
  }
}
