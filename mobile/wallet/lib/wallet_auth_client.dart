import 'package:flutter_appauth/flutter_appauth.dart';

import 'p24_android_diagnostics.dart';

abstract interface class WalletAuthClient {
  Future<String?> signIn();
  Future<String?> refreshAccessToken();
  Future<void> signOut();
}

class AppAuthWalletAuthClient implements WalletAuthClient {
  AppAuthWalletAuthClient({FlutterAppAuth? appAuth})
      : _appAuth = appAuth ?? const FlutterAppAuth();

  static const issuer = String.fromEnvironment('CHOLONET_OIDC_ISSUER');
  static const clientId = String.fromEnvironment(
    'CHOLONET_OIDC_CLIENT_ID',
    defaultValue: 'wallet-mobile',
  );
  static const redirectUrl = String.fromEnvironment(
    'CHOLONET_OIDC_REDIRECT_URL',
    defaultValue: 'dev.cholopay.wallet:/oauth2redirect',
  );
  static const localHttp = bool.fromEnvironment(
    'CHOLONET_OIDC_ALLOW_LOCAL_HTTP',
    defaultValue: false,
  );

  final FlutterAppAuth _appAuth;
  String? _refreshToken;
  String? _idToken;
  int _sessionGeneration = 0;

  bool get isConfigured => issuer.isNotEmpty;

  Uri get _issuerUri {
    if (!isConfigured) {
      throw StateError('Configura CHOLONET_OIDC_ISSUER para iniciar sesión.');
    }
    var uri = Uri.parse(issuer);
    const localHost = {'localhost', '127.0.0.1', '10.0.2.2'};
    if (uri.scheme != 'https' &&
        !(localHttp && uri.scheme == 'http' && localHost.contains(uri.host))) {
      throw StateError('El inicio de sesión requiere HTTPS, salvo en desarrollo local aislado.');
    }
    if (uri.host.isEmpty || uri.userInfo.isNotEmpty || uri.query.isNotEmpty || uri.fragment.isNotEmpty) {
      throw StateError('El emisor OIDC configurado no es válido.');
    }
    return uri;
  }

  @override
  Future<String?> signIn() async {
    P24AndroidDiagnostics.emit('auth=authorize_started');
    AuthorizationTokenResponse result;
    try {
      result = await _appAuth.authorizeAndExchangeCode(
        AuthorizationTokenRequest(
        clientId,
        redirectUrl,
        issuer: _issuerUri.toString(),
        scopes: const ['openid', 'profile'],
          allowInsecureConnections: localHttp,
        ),
      );
      P24AndroidDiagnostics.emit('auth=authorize_completed');
    } on FlutterAppAuthUserCancelledException {
      P24AndroidDiagnostics.emit('auth=user_cancelled');
      return null;
    } catch (error) {
      P24AndroidDiagnostics.emit('auth=authorize_failed errorType=${error.runtimeType}');
      rethrow;
    }
    final token = result.accessToken;
    if (token == null || token.isEmpty) {
      P24AndroidDiagnostics.emit('auth=completed_without_access_token');
      return null;
    }
    _refreshToken = result.refreshToken;
    _idToken = result.idToken;
    P24AndroidDiagnostics.emit('auth=access_token_received');
    return token;
  }

  @override
  Future<String?> refreshAccessToken() async {
    final refreshToken = _refreshToken;
    if (refreshToken == null) return null;
    final sessionGeneration = _sessionGeneration;
    final result = await _appAuth.token(
      TokenRequest(
        clientId,
        redirectUrl,
        issuer: _issuerUri.toString(),
        refreshToken: refreshToken,
        scopes: const ['openid', 'profile'],
        allowInsecureConnections: localHttp,
      ),
    );
    if (sessionGeneration != _sessionGeneration) return null;
    _refreshToken = result.refreshToken ?? refreshToken;
    _idToken = result.idToken ?? _idToken;
    return result.accessToken;
  }

  @override
  Future<void> signOut() async {
    final idToken = _idToken;
    if (idToken != null && isConfigured) {
      try {
        await _appAuth.endSession(
          EndSessionRequest(
            idTokenHint: idToken,
            postLogoutRedirectUrl: redirectUrl,
            issuer: _issuerUri.toString(),
            allowInsecureConnections: localHttp,
          ),
        );
      } catch (_) {
        // The local session is cleared even when the provider logout endpoint is unavailable.
      } finally {
        _clearTokens();
      }
    } else {
      _clearTokens();
    }
  }

  void _clearTokens() {
    ++_sessionGeneration;
    _refreshToken = null;
    _idToken = null;
  }
}
