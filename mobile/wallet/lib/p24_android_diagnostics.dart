import 'package:flutter/foundation.dart';

final class P24AndroidDiagnostics {
  P24AndroidDiagnostics._();

  static const _enabled = bool.fromEnvironment(
    'CHOLONET_P24_ANDROID_DIAGNOSTICS',
    defaultValue: false,
  );

  static void emit(String event) {
    if (!kDebugMode || !_enabled) return;
    debugPrint('P24_ANDROID_DIAG $event');
  }
}
