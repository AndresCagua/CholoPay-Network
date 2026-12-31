import 'package:flutter/foundation.dart' show debugPrint, kDebugMode;
import 'package:flutter_test/flutter_test.dart';
import 'package:cholopay_wallet/p24_android_diagnostics.dart';

void main() {
  test('emits markers only for an opted-in debug build', () {
    const optedIn = bool.fromEnvironment(
      'CHOLONET_P24_ANDROID_DIAGNOSTICS',
      defaultValue: false,
    );
    final messages = <String>[];
    final previousDebugPrint = debugPrint;
    debugPrint = (message, {wrapWidth}) {
      if (message != null) messages.add(message);
    };
    addTearDown(() => debugPrint = previousDebugPrint);

    P24AndroidDiagnostics.emit('auth=authorize_started');

    if (kDebugMode && optedIn) {
      expect(messages, ['P24_ANDROID_DIAG auth=authorize_started']);
    } else {
      expect(messages, isEmpty);
    }
  });
}
