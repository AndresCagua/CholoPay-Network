import 'package:cholopay_wallet/wallet_payment_attempt_store.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

class _LegacyStore implements LegacyPaymentAttemptStorage {
  final Map<String, String> values = {};
  bool failAfterDelete = false;

  @override
  Future<String?> read(String key) async => values[key];

  @override
  Future<void> delete(String key) async {
    values.remove(key);
    if (failAfterDelete) throw StateError('legacy delete failed after removal');
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('cholopay/wallet_attempts');
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  const attempt = WalletPaymentAttempt(
    sourceAccountId: 'account-a',
    payload: 'qr-data',
    idempotencyKey: 'stable-key',
  );

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('legacy cleanup failure does not erase the durable authoritative attempt', () async {
    final native = <String, String>{};
    final legacy = _LegacyStore()
      ..values['wallet.qr.attempt.aWRlbnRpdHktYQ'] =
          '{"sourceAccountId":"account-a","payload":"qr-data","idempotencyKey":"stable-key"}';
    legacy.failAfterDelete = true;
    messenger.setMockMethodCallHandler(channel, (call) async {
      final args = Map<String, Object?>.from(call.arguments! as Map);
      final key = args['key']! as String;
      switch (call.method) {
        case 'read':
          return native[key];
        case 'write':
          native[key] = args['value']! as String;
          return true;
        case 'delete':
          native.remove(key);
          return true;
        default:
          throw StateError('unexpected method');
      }
    });
    final store = SecureWalletPaymentAttemptStore(
      channel: channel,
      legacyStorage: legacy,
    );
    await store.save('identity-a', attempt);
    await expectLater(store.clear('identity-a'), throwsStateError);
    expect(native, contains('wallet.qr.attempt.aWRlbnRpdHktYQ'));
  });

  test('save completes only after native durable write acknowledgement', () async {
    var committed = false;
    messenger.setMockMethodCallHandler(channel, (call) async {
      expect(call.method, 'write');
      expect(committed, isFalse);
      committed = true;
      return true;
    });
    await SecureWalletPaymentAttemptStore(channel: channel).save('identity-a', attempt);
    expect(committed, isTrue);
  });

  test('failed encryption/channel write fails closed', () async {
    messenger.setMockMethodCallHandler(channel, (_) async => throw PlatformException(code: 'secure_store_failure'));
    await expectLater(
      SecureWalletPaymentAttemptStore(channel: channel).save('identity-a', attempt),
      throwsA(isA<PlatformException>()),
    );
  });

  test('false commit acknowledgement fails closed', () async {
    messenger.setMockMethodCallHandler(channel, (_) async => false);
    await expectLater(
      SecureWalletPaymentAttemptStore(channel: channel).save('identity-a', attempt),
      throwsA(isA<StateError>()),
    );
  });

  test('new-store read errors are not treated as absence', () async {
    messenger.setMockMethodCallHandler(channel, (_) async => throw PlatformException(code: 'secure_store_failure'));
    await expectLater(
      SecureWalletPaymentAttemptStore(channel: channel).load('identity-a'),
      throwsA(isA<PlatformException>()),
    );
  });
}
