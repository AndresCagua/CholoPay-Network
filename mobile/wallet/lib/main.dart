import 'dart:convert';
import 'dart:developer' as developer;

import 'package:flutter/material.dart';
import 'cholokey_payment_client.dart';
import 'wallet_auth_client.dart';
import 'obligations_client.dart';
import 'wallet_payment_attempt_store.dart';
import 'p24_android_diagnostics.dart';


void main() {
  const apiBaseUrl = String.fromEnvironment('CHOLONET_WALLET_API_BASE_URL');
  const allowLocalHttp = bool.fromEnvironment(
    'CHOLONET_OIDC_ALLOW_LOCAL_HTTP',
    defaultValue: false,
  );
  final apiUri = apiBaseUrl.isEmpty ? null : Uri.parse(apiBaseUrl);
  const localHosts = {'localhost', '127.0.0.1', '10.0.2.2'};
  if (apiUri != null &&
      apiUri.scheme != 'https' &&
      !(allowLocalHttp && apiUri.scheme == 'http' && localHosts.contains(apiUri.host))) {
    throw StateError('La API de la wallet requiere HTTPS, salvo en desarrollo local aislado.');
  }
  final CholoKeyPaymentsClient? paymentsClient = apiUri == null
      ? null
      : HttpCholoKeyPaymentsClient(baseUri: apiUri);
  runApp(CholoPayWalletApp(
    choloKeyPaymentsClient: paymentsClient,
    walletAuthClient: AppAuthWalletAuthClient(),
  ));
}

class CholoPayWalletApp extends StatelessWidget {
  const CholoPayWalletApp({
    super.key,
    this.obligationsClient = const SyntheticObligationsClient(),
    this.choloKeyPaymentsClient,
    this.walletAuthClient,
    this.paymentAttemptStore,
  });

  final ObligationsClient obligationsClient;
  final CholoKeyPaymentsClient? choloKeyPaymentsClient;
  final WalletAuthClient? walletAuthClient;
  final WalletPaymentAttemptStore? paymentAttemptStore;

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Billetera CholoPay',
      theme: ThemeData(
        colorScheme: ColorScheme.fromSeed(
          seedColor: const Color(0xffc5a3ff),
          brightness: Brightness.dark,
        ),
        scaffoldBackgroundColor: const Color(0xff221a36),
        useMaterial3: true,
      ),
      home: WalletShell(
        obligationsClient: obligationsClient,
        choloKeyPaymentsClient: choloKeyPaymentsClient,
        walletAuthClient: walletAuthClient,
        paymentAttemptStore: paymentAttemptStore,
      ),
    );
  }
}

class WalletSession {
  const WalletSession({
    required this.sessionId,
    required this.participantId,
    required this.accountIds,
    required this.scopes,
  });

  final String sessionId;
  final String participantId;
  final List<String> accountIds;
  final List<String> scopes;
}

const sessionFixture = WalletSession(
  sessionId: 'sess-0001',
  participantId: 'COSTA',
  accountIds: [],
  scopes: ['obligations:demo'],
);

class WalletShell extends StatefulWidget {
  const WalletShell({
    super.key,
    required this.obligationsClient,
    this.choloKeyPaymentsClient,
    this.walletAuthClient,
    this.paymentAttemptStore,
  });

  final ObligationsClient obligationsClient;
  final CholoKeyPaymentsClient? choloKeyPaymentsClient;
  final WalletAuthClient? walletAuthClient;
  final WalletPaymentAttemptStore? paymentAttemptStore;

  @override
  State<WalletShell> createState() => _WalletShellState();
}

class _WalletShellState extends State<WalletShell> {
  final TextEditingController _qrPayloadController = TextEditingController();
  String? _accessToken;
  String? _bankSessionId;
  WalletPaymentAttemptStore get _attemptStore =>
      widget.paymentAttemptStore ?? SecureWalletPaymentAttemptStore();
  bool _authenticating = false;
  Object? _authError;
  bool get _isSignedIn => _accessToken != null && _accessToken!.isNotEmpty;
  final TextEditingController _amountController = TextEditingController();
  List<WalletPaymentAccount> sourceAccounts = const [];
  WalletPaymentAccount? selectedAccount;
  bool accountsLoading = false;
  bool accountsLoaded = false;
  Object? accountsError;
  bool paymentLoading = false;
  Object? paymentError;
  QrPaymentResult? paymentResult;
  QrPaymentPreview? qrPreview;
  String? reviewedPayload;
  String? reviewedAccountId;
  String? pendingIdempotencyKey;
  bool _uncertainPaymentAttempt = false;
  bool paymentCleanupPending = false;
  bool _attemptStoreUnavailable = false;
  int _accountsRequestGeneration = 0;
  String? _retryToken;
  String? _retryAccountId;
  String? _retryPayload;
  int? _retryAmountMinor;
  bool obligationsLoading = true;
  Object? obligationsError;
  List<Obligation> obligations = const [];
  final Map<String, PaymentIntent> paymentIntents = {};

  @override
  void initState() {
    super.initState();
    _loadObligations();
  }

  @override
  void dispose() {
    _qrPayloadController.dispose();
    _amountController.dispose();
    super.dispose();
  }

  Future<void> _loadObligations() async {
    try {
      final result = await widget.obligationsClient.fetchObligations(
        participantId: sessionFixture.participantId,
      );
      if (!mounted) return;
      setState(() {
        obligations = result;
        obligationsLoading = false;
      });
    } catch (error) {
      if (!mounted) return;
      setState(() {
        obligationsError = error;
        obligationsLoading = false;
      });
    }
  }

  Future<void> _signIn() async {
    P24AndroidDiagnostics.emit('ui=sign_in_started');
    final auth = widget.walletAuthClient;
    if (auth == null || _authenticating) return;
    setState(() { _authenticating = true; _authError = null; });
    try {
      final token = await auth.signIn();
      if (!mounted) return;
      if (token == null || token.isEmpty) {
        P24AndroidDiagnostics.emit('ui=sign_in_cancelled_or_missing_token');
        setState(() { _authenticating = false; });
        return;
      }
      P24AndroidDiagnostics.emit('ui=access_token_received');
      final payments = widget.choloKeyPaymentsClient;
      if (payments == null) throw StateError('API de wallet no configurada.');
      P24AndroidDiagnostics.emit('wallet=session_request_started');
      final sessionId = await payments.fetchWalletSessionId(customerToken: token);
      P24AndroidDiagnostics.emit('wallet=session_request_completed');
      WalletPaymentAttempt? savedAttempt;
      var attemptStoreUnavailable = false;
      try {
        savedAttempt = await _attemptStore.load(sessionId);
      } catch (_) {
        attemptStoreUnavailable = true;
      }
      if (!mounted) return;
      setState(() {
        _accessToken = token;
        _bankSessionId = sessionId;
        _authenticating = false;
        _attemptStoreUnavailable = attemptStoreUnavailable;
        if (savedAttempt != null) {
          _retryAccountId = savedAttempt.sourceAccountId;
          _retryPayload = savedAttempt.payload;
          _retryAmountMinor = savedAttempt.amountMinor;
          pendingIdempotencyKey = savedAttempt.idempotencyKey;
          _uncertainPaymentAttempt = true;
          _qrPayloadController.text = savedAttempt.payload;
          _amountController.text = savedAttempt.amountMinor == null
              ? '' : (savedAttempt.amountMinor! / 100).toStringAsFixed(2);
        } else {
          pendingIdempotencyKey = null;
          _uncertainPaymentAttempt = false;
          _clearRetryDraft();
          _qrPayloadController.clear();
          _amountController.clear();
          paymentResult = null;
          paymentCleanupPending = false;
          paymentError = attemptStoreUnavailable
              ? const FormatException('No se pudo leer el intento guardado. No inicies otro pago; cierra sesión y vuelve a intentarlo.')
              : null;
        }
      });
      await _loadAccounts();
    } catch (error) {
      P24AndroidDiagnostics.emit('ui=sign_in_failed errorType=${error.runtimeType}');
      if (!mounted) return;
      setState(() {
        _authenticating = false;
        _accessToken = null;
        _bankSessionId = null;
        _authError = 'No se pudo iniciar sesión. Inténtalo de nuevo.';
      });
    }
  }

  Future<void> _signOut() async {
    final auth = widget.walletAuthClient;
    ++_accountsRequestGeneration;
    setState(() {
      _accessToken = null;
      _bankSessionId = null;
      _retryToken = null;
      _retryAccountId = null;
      _retryPayload = null;
      _retryAmountMinor = null;
      pendingIdempotencyKey = null;
      _uncertainPaymentAttempt = false;
      _attemptStoreUnavailable = false;
      paymentCleanupPending = false;
      paymentResult = null;
      paymentError = null;
      _qrPayloadController.clear();
      _amountController.clear();
      sourceAccounts = const [];
      selectedAccount = null;
      accountsLoaded = false;
      accountsLoading = false;
      accountsError = null;
    });
    await auth?.signOut();
  }

  Future<void> _loadAccounts() async {
    final client = widget.choloKeyPaymentsClient;
    final token = _accessToken ?? '';
    final requestGeneration = ++_accountsRequestGeneration;
    if (client == null) {
      setState(() => accountsError =
          'Configura CHOLONET_WALLET_API_BASE_URL para usar el pago QR.');
      return;
    }
    if (token.isEmpty) return;
    P24AndroidDiagnostics.emit('accounts=fetch_started');
    setState(() {
      accountsLoading = true;
      accountsLoaded = false;
      accountsError = null;
      paymentResult = null;
      if (!_attemptStoreUnavailable) paymentError = null;
      sourceAccounts = const [];
      selectedAccount = null;
    });
    try {
      final result = await client.fetchAccounts(customerToken: token);
      P24AndroidDiagnostics.emit('accounts=fetch_completed count=${result.length}');
      if (!mounted || requestGeneration != _accountsRequestGeneration) return;
      setState(() {
        sourceAccounts = result;
        selectedAccount = result.isEmpty ? null : result.first;
        accountsLoading = false;
        accountsLoaded = true;
      });
      P24AndroidDiagnostics.emit('ui=account_state_updated count=${result.length}');
    } catch (error) {
      final status = error is WalletHttpException ? error.statusCode : 'none';
      P24AndroidDiagnostics.emit(
          'accounts=fetch_failed errorType=${error.runtimeType} status=$status');
      if (error is WalletHttpException && error.statusCode == 401) {
        try {
          final refreshed = await widget.walletAuthClient?.refreshAccessToken();
          if (refreshed != null && refreshed.isNotEmpty && mounted &&
              requestGeneration == _accountsRequestGeneration) {
            setState(() => _accessToken = refreshed);
            try {
              P24AndroidDiagnostics.emit('accounts=refresh_retry_started');
              final result = await client.fetchAccounts(customerToken: refreshed);
              P24AndroidDiagnostics.emit('accounts=refresh_retry_completed count=${result.length}');
              if (!mounted || requestGeneration != _accountsRequestGeneration) return;
              setState(() {
                sourceAccounts = result;
                selectedAccount = result.isEmpty ? null : result.first;
                accountsLoading = false;
                accountsLoaded = true;
              });
              P24AndroidDiagnostics.emit('ui=account_state_updated count=${result.length}');
              return;
            } catch (retryError) {
              P24AndroidDiagnostics.emit(
                  'accounts=refresh_retry_failed errorType=${retryError.runtimeType}');
              if (!mounted || requestGeneration != _accountsRequestGeneration) return;
              if (retryError is WalletHttpException && retryError.statusCode == 401) {
                // A second authentication rejection means the refreshed session expired.
              } else {
                setState(() {
                  accountsError = 'No se pudieron cargar las cuentas. Inténtalo de nuevo.';
                  accountsLoading = false;
                  accountsLoaded = false;
                });
                return;
              }
            }
          }
        } catch (_) {
          // Expired sessions return to the explicit sign-in path below.
        }
        if (mounted && requestGeneration == _accountsRequestGeneration) {
          setState(() {
            _accessToken = null;
            sourceAccounts = const [];
            selectedAccount = null;
            accountsLoading = false;
            accountsLoaded = false;
            accountsError = null;
            _authError = 'La sesión venció. Inicia sesión de nuevo.';
          });
          return;
        }
      }
      if (!mounted || requestGeneration != _accountsRequestGeneration) return;
      setState(() {
        accountsError = 'No se pudieron cargar las cuentas. Inténtalo de nuevo.';
        accountsLoading = false;
        accountsLoaded = false;
      });
    }
  }

  Future<void> _previewQr() async {
    final client = widget.choloKeyPaymentsClient;
    final token = _accessToken ?? '';
    final payload = _qrPayloadController.text.trim();
    P24AndroidDiagnostics.emit(
      'qr_preview=invoked client=${client != null} token_present=${token.isNotEmpty} '
      'payload_present=${payload.isNotEmpty} busy=$paymentLoading',
    );
    if (client == null || token.isEmpty || payload.isEmpty || paymentLoading) return;
    int? amountMinor;
    setState(() { paymentLoading = true; paymentError = null; qrPreview = null; });
    try {
      final preview = await client.previewQr(customerToken: token, payload: payload);
      P24AndroidDiagnostics.emit('qr_preview=response_parsed');
      if (preview.kind == 'STATIC') {
        if (preview.currency == null) {
          throw const FormatException('No se pudo verificar la moneda del QR.');
        }
        amountMinor = _parseAmountMinor(_amountController.text);
        if (amountMinor == null) {
          throw const FormatException('Ingresa un importe positivo para el QR estático.');
        }
      }
      if (preview.kind == 'DYNAMIC') {
        amountMinor = preview.amountMinor;
        _amountController.text = (amountMinor! / 100).toStringAsFixed(2);
      }
      if (preview.currency != 'USD' || selectedAccount?.currency != preview.currency) {
        throw const FormatException('No se pudo verificar una moneda compatible con la cuenta de origen.');
      }
      if (!mounted) return;
      setState(() { qrPreview = preview; reviewedPayload = payload; reviewedAccountId = selectedAccount?.id; paymentLoading = false; });
      P24AndroidDiagnostics.emit('qr_preview=render_state_ready');
    } catch (error) {
      final status = error is WalletHttpException ? error.statusCode : 'none';
      P24AndroidDiagnostics.emit('qr_preview=failed status=$status');
      if (!mounted) return;
      setState(() { paymentLoading = false; paymentError = error; qrPreview = null; });
    }
  }

  void _invalidateQrReview() {
    if (qrPreview == null) return;
    setState(() { qrPreview = null; reviewedPayload = null; reviewedAccountId = null; });
  }

  Future<void> _retryPaymentCleanup() async {
    final sessionId = _bankSessionId;
    if (!paymentCleanupPending || sessionId == null || paymentLoading) return;
    setState(() { paymentLoading = true; paymentError = null; });
    try {
      await _attemptStore.clear(sessionId);
      if (!mounted) return;
      setState(() {
        paymentCleanupPending = false;
        paymentLoading = false;
        pendingIdempotencyKey = null;
        _uncertainPaymentAttempt = false;
        _clearRetryDraft();
      });
    } catch (_) {
      if (!mounted) return;
      setState(() {
        paymentLoading = false;
        paymentError = 'No se pudo limpiar el intento guardado. El resultado confirmado se mantiene; vuelve a intentar la limpieza antes de iniciar otro pago.';
      });
    }
  }

  // The bank checks replay for this request's key before returning expiry.
  // A generic conflict cannot establish whether that attempt took effect.
  static bool _isQrExpiry(Object error) {
    if (error is! WalletHttpException || error.statusCode != 409) return false;
    try {
      final problem = jsonDecode(error.body);
      return problem is Map<String, dynamic> &&
          problem['status'] is int && problem['status'] == 409 &&
          problem['code'] == 'payload_expired' &&
          problem['type'] == 'https://api.cholopay.dev/problems/payload_expired' &&
          problem['title'] is String && (problem['title'] as String).isNotEmpty &&
          problem['detail'] is String && (problem['detail'] as String).isNotEmpty;
    } on FormatException {
      return false;
    }
  }

  Future<void> _payQr() async {
    final client = widget.choloKeyPaymentsClient;
    if (client == null || paymentLoading || paymentResult != null ||
        _attemptStoreUnavailable) {
      return;
    }

    late final String token;
    late final String accountId;
    late final String payload;
    late final int? amountMinor;
    final isRetry = pendingIdempotencyKey != null;
    if (isRetry) {
      token = _accessToken ?? _retryToken!;
      accountId = _retryAccountId!;
      payload = _retryPayload!;
      amountMinor = _retryAmountMinor;
    } else {
      token = _accessToken ?? '';
      accountId = selectedAccount?.id ?? '';
      payload = _qrPayloadController.text.trim();
      if (qrPreview == null || reviewedPayload != payload ||
          reviewedAccountId != accountId) {
        setState(() => paymentError = const FormatException('Verifica el QR y revisa sus datos antes de continuar.'));
        return;
      }
      try {
        amountMinor = _parseAmountMinor(_amountController.text);
      } on FormatException catch (error) {
        setState(() => paymentError = error);
        return;
      }
      if (token.isEmpty || accountId.isEmpty || payload.isEmpty) {
        setState(() => paymentError =
            'Inicia sesión, selecciona una cuenta propia y pega el código QR.');
        return;
      }
      final sessionId = _bankSessionId;
      if (sessionId == null || sessionId.isEmpty) {
        setState(() => paymentError = const FormatException('No se pudo verificar la sesión bancaria.'));
        return;
      }
      final attempt = WalletPaymentAttempt(
        sourceAccountId: accountId,
        payload: payload,
        amountMinor: amountMinor,
        idempotencyKey: 'wallet-qr-${DateTime.now().toUtc().microsecondsSinceEpoch}',
      );
      setState(() { paymentLoading = true; paymentError = null; });
      try {
        await _attemptStore.save(sessionId, attempt);
      } catch (_) {
        setState(() {
          paymentLoading = false;
          paymentError = const FormatException('No se pudo guardar de forma segura el intento. El pago no se envió.');
        });
        return;
      }
      _retryToken = token;
      _retryAccountId = accountId;
      _retryPayload = payload;
      _retryAmountMinor = amountMinor;
      pendingIdempotencyKey = attempt.idempotencyKey;
    }

    if (isRetry) {
      setState(() { paymentLoading = true; paymentError = null; });
      try {
        final authorized = await client.fetchAccounts(customerToken: _accessToken ?? '');
        if (!mounted) return;
        if (!authorized.any((account) => account.id == _retryAccountId)) {
          setState(() {
            paymentLoading = false;
            paymentError = const FormatException('La cuenta de origen ya no está disponible para esta sesión.');
          });
          return;
        }
      } catch (_) {
        if (!mounted) return;
        setState(() {
          paymentLoading = false;
          paymentError = const FormatException('No se pudo verificar la cuenta autorizada. Vuelve a cargar tus cuentas.');
        });
        return;
      }
    }
    final idempotencyKey = pendingIdempotencyKey!;
    developer.log(
      'event=attempt_started retry=$isRetry amountMinor=${amountMinor ?? 'omitted'} '
      'qrPayloadLength=${payload.length} idempotencyKey=$idempotencyKey',
      name: 'CholoPayWallet.payment',
    );
    setState(() {
      paymentLoading = true;
      paymentError = null;
    });
    try {
      final result = await client.payQr(
        customerToken: token,
        sourceAccountId: accountId,
        payload: payload,
        amountMinor: amountMinor,
        idempotencyKey: idempotencyKey,
      );
      developer.log(
        'event=attempt_result state=${result.state} amountMinor=${result.amountMinor} '
        'currency=${result.currency} transferIdPresent=${result.transferId.isNotEmpty} '
        'journalIdPresent=${result.journalId != null}',
        name: 'CholoPayWallet.payment',
      );
      if (!mounted) return;
      final terminal = result.isRejected || result.isCompleted;
      var cleanupPending = false;
      if (terminal && _bankSessionId != null) {
        try {
          await _attemptStore.clear(_bankSessionId!);
        } catch (_) {
          cleanupPending = true;
        }
      }
      final retainAttempt = !terminal || cleanupPending;
      setState(() {
        paymentResult = result;
        paymentLoading = false;
        paymentCleanupPending = cleanupPending;
        if (cleanupPending) {
          paymentError = 'El banco confirmó el resultado, pero no se pudo limpiar el intento guardado. Reintenta la limpieza antes de iniciar otro pago.';
        }
        if (retainAttempt) {
          // Keep a failed cleanup durable without misclassifying its confirmed
          // bank result as uncertain. Nonterminal outcomes remain uncertain.
          _uncertainPaymentAttempt = !terminal;
        } else {
          pendingIdempotencyKey = null;
          _uncertainPaymentAttempt = false;
          _clearRetryDraft();
        }
      });
    } catch (error) {
      final httpStatus = error is WalletHttpException ? error.statusCode : null;
      final expired = _isQrExpiry(error);
      final definitiveRejection = expired ||
          (!_uncertainPaymentAttempt && httpStatus != null &&
              httpStatus >= 400 && httpStatus < 500 && httpStatus != 409);
      developer.log(
        'event=attempt_error errorType=${error.runtimeType} '
        'httpStatus=${httpStatus ?? 'none'} definitiveRejection=$definitiveRejection '
        'previouslyUncertain=$_uncertainPaymentAttempt keyRetainedForRetry=${!definitiveRejection} '
        'idempotencyKey=$idempotencyKey',
        name: 'CholoPayWallet.payment',
      );
      if (!mounted) return;
      var cleanupPending = false;
      if (definitiveRejection && _bankSessionId != null) {
        try {
          await _attemptStore.clear(_bankSessionId!);
        } catch (_) {
          cleanupPending = true;
        }
      }
      if (!mounted) return;
      setState(() {
        paymentError = cleanupPending
            ? const FormatException('El banco rechazó el pago, pero no se pudo limpiar el intento guardado. Reintenta la limpieza antes de iniciar otro pago.')
            : error;
        paymentLoading = false;
        paymentCleanupPending = cleanupPending;
        _uncertainPaymentAttempt = !definitiveRejection;
        if (definitiveRejection) {
          qrPreview = null;
          reviewedPayload = null;
          reviewedAccountId = null;
          if (!cleanupPending) {
            pendingIdempotencyKey = null;
            _clearRetryDraft();
          }
        }
      });
    }
  }

  int? _parseAmountMinor(String input) {
    final value = input.trim();
    if (value.isEmpty) return null;
    if (!RegExp(r'^\d+(?:\.\d{1,2})?$').hasMatch(value)) {
      throw const FormatException(
          'Usa un importe en USD con hasta dos decimales.');
    }
    final parts = value.split('.');
    final whole = int.parse(parts.first);
    final cents =
        parts.length == 1 ? 0 : int.parse(parts.last.padRight(2, '0'));
    final amount = whole * 100 + cents;
    if (amount <= 0) {
      throw const FormatException('El importe debe ser mayor a cero.');
    }
    return amount;
  }

  void _clearRetryDraft() {
    _retryToken = null;
    _retryAccountId = null;
    _retryPayload = null;
    _retryAmountMinor = null;
  }

  Future<void> _retryUnknownPayment() async {
    setState(() {
      paymentResult = null;
      paymentError = null;
    });
    await _payQr();
  }

  void _startNewPayment() {
    if (paymentCleanupPending) return;
    setState(() {
      paymentResult = null;
      paymentError = null;
      pendingIdempotencyKey = null;
      _uncertainPaymentAttempt = false;
      _clearRetryDraft();
      _qrPayloadController.clear();
      _amountController.clear();
      qrPreview = null;
      reviewedPayload = null;
      reviewedAccountId = null;
    });
  }

  Future<void> _startObligationPayment(Obligation obligation) async {
    try {
      final intent = await widget.obligationsClient.startPayment(
        participantId: sessionFixture.participantId,
        obligationId: obligation.id,
        idempotencyKey: 'wallet-${obligation.id}',
        amount: (obligation.amountMinor / 100).toStringAsFixed(2),
        service: obligation.kind,
        invoiceId: obligation.biller == 'utilities' ? obligation.id : null,
        currency: obligation.currency,
      );
      if (!mounted) return;
      setState(() => paymentIntents[obligation.id] = intent);
    } catch (error) {
      if (!mounted) return;
      setState(() => obligationsError = error);
    }
  }

  @override
  Widget build(BuildContext context) {
    final paymentLocked = paymentLoading ||
        paymentCleanupPending ||
        pendingIdempotencyKey != null ||
        paymentResult != null ||
        _attemptStoreUnavailable;
    return Scaffold(
      appBar: AppBar(
        title: const Text('Billetera CholoPay'),
        actions: const [
          Padding(padding: EdgeInsets.all(16), child: Icon(Icons.lock_outline))
        ],
      ),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(16, 12, 16, 32),
        children: [
          _PaymentBanner(configured: widget.choloKeyPaymentsClient != null),
          const SizedBox(height: 16),
          _QrPaymentCard(
            qrPayloadController: _qrPayloadController,
            signedIn: _isSignedIn,
            authenticating: _authenticating,
            authError: _authError,
            onSignIn: _signIn,
            onSignOut: _signOut,
            onRetryAccounts: _loadAccounts,
            amountController: _amountController,
            accounts: sourceAccounts,
            selectedAccount: selectedAccount,
            accountsLoading: accountsLoading,
            accountsLoaded: accountsLoaded,
            accountsError: accountsError,
            paymentLoading: paymentLoading,
            paymentLocked: paymentLocked,
            paymentError: paymentError,
            paymentResult: paymentResult,
            paymentCleanupPending: paymentCleanupPending,
            onRetryPaymentCleanup: _retryPaymentCleanup,
            hasClient: widget.choloKeyPaymentsClient != null,
            retrying: pendingIdempotencyKey != null,
            onAccountChanged: (account) => setState(() {
              selectedAccount = account;
              qrPreview = null;
              reviewedPayload = null;
              reviewedAccountId = null;
            }),
            onPreview: _previewQr,
            onInputChanged: _invalidateQrReview,
            onQrPayloadFocusChanged: (focused) {
              P24AndroidDiagnostics.emit('qr_payload_focus=$focused');
            },
            onEditReview: () => setState(() {
              qrPreview = null;
              reviewedPayload = null;
              reviewedAccountId = null;
            }),
            qrPreview: qrPreview,
            onPay: _payQr,
            onRetry: _retryUnknownPayment,
            onNewPayment: _startNewPayment,
          ),
          const SizedBox(height: 16),
          _ObligationsCard(
            loading: obligationsLoading,
            error: obligationsError,
            obligations: obligations,
            paymentIntents: paymentIntents,
            onStartPayment: _startObligationPayment,
          ),
        ],
      ),
    );
  }
}

class _ObligationsCard extends StatelessWidget {
  const _ObligationsCard({
    required this.loading,
    required this.error,
    required this.obligations,
    required this.paymentIntents,
    required this.onStartPayment,
  });

  final bool loading;
  final Object? error;
  final List<Obligation> obligations;
  final Map<String, PaymentIntent> paymentIntents;
  final Future<void> Function(Obligation obligation) onStartPayment;

  @override
  Widget build(BuildContext context) {
    if (loading) {
      return const Card(
        child: Padding(
          padding: EdgeInsets.all(20),
          child: Text('Cargando obligaciones…'),
        ),
      );
    }
    if (error != null) {
      final message = error.toString().replaceFirst('Exception: ', '');
      return Card(
        child: ListTile(
          leading: const Icon(Icons.error_outline),
          title: const Text('No se pudieron consultar las obligaciones'),
          subtitle: Text(message),
        ),
      );
    }
    if (obligations.isEmpty) {
      return const Card(
        child: ListTile(
          leading: Icon(Icons.receipt_long_outlined),
          title: Text('No hay obligaciones abiertas'),
          subtitle:
              Text('La consulta participant-scoped no devolvió obligaciones.'),
        ),
      );
    }
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const Text('Obligaciones sintéticas',
                style: TextStyle(fontWeight: FontWeight.bold)),
            const SizedBox(height: 8),
            for (final obligation in obligations)
              ListTile(
                contentPadding: EdgeInsets.zero,
                title: Text(obligation.description),
                subtitle: Text(
                  'Participante ${obligation.participantId} · ${obligation.status} · '
                  '\$${(obligation.amountMinor / 100).toStringAsFixed(2)} ${obligation.currency}',
                ),
                trailing: paymentIntents[obligation.id] == null
                    ? OutlinedButton(
                        key: Key('pay-obligation-${obligation.id}'),
                        onPressed: () => onStartPayment(obligation),
                        child: const Text('Iniciar pago'),
                      )
                    : Text(
                        'Pago iniciado: ${paymentIntents[obligation.id]!.state}'),
              ),
          ],
        ),
      ),
    );
  }
}

class _PaymentBanner extends StatelessWidget {
  const _PaymentBanner({required this.configured});

  final bool configured;

  @override
  Widget build(BuildContext context) => Card(
        color: Theme.of(context).colorScheme.secondaryContainer,
        child: ListTile(
          leading: const Icon(Icons.qr_code_2),
          title: const Text('Pago CholoKey/QR'),
          subtitle: Text(configured
              ? 'Inicia sesión para consultar tus cuentas. El estado PENDIENTE no implica liquidación.'
              : 'API sin configurar: define CHOLONET_WALLET_API_BASE_URL para habilitar el pago.'),
        ),
      );
}

class _QrPaymentCard extends StatelessWidget {
  const _QrPaymentCard({
    required this.qrPayloadController,
    required this.signedIn,
    required this.authenticating,
    required this.authError,
    required this.onSignIn,
    required this.onSignOut,
    required this.onRetryAccounts,
    required this.amountController,
    required this.accounts,
    required this.selectedAccount,
    required this.accountsLoading,
    required this.accountsLoaded,
    required this.accountsError,
    required this.paymentLoading,
    required this.paymentLocked,
    required this.paymentError,
    required this.paymentResult,
    required this.paymentCleanupPending,
    required this.onRetryPaymentCleanup,
    required this.hasClient,
    required this.retrying,
    required this.onAccountChanged,
    required this.onPreview,
    required this.onInputChanged,
    required this.onQrPayloadFocusChanged,
    required this.onEditReview,
    required this.qrPreview,
    required this.onPay,
    required this.onRetry,
    required this.onNewPayment,
  });

  final TextEditingController qrPayloadController;
  final bool signedIn;
  final bool authenticating;
  final Object? authError;
  final VoidCallback onSignIn;
  final VoidCallback onSignOut;
  final Future<void> Function() onRetryAccounts;
  final TextEditingController amountController;
  final List<WalletPaymentAccount> accounts;
  final WalletPaymentAccount? selectedAccount;
  final bool accountsLoading;
  final bool accountsLoaded;
  final Object? accountsError;
  final bool paymentLoading;
  final bool paymentLocked;
  final Object? paymentError;
  final QrPaymentResult? paymentResult;
  final bool paymentCleanupPending;
  final Future<void> Function() onRetryPaymentCleanup;
  final bool hasClient;
  final bool retrying;
  final ValueChanged<WalletPaymentAccount?> onAccountChanged;
  final Future<void> Function() onPreview;
  final VoidCallback onInputChanged;
  final ValueChanged<bool> onQrPayloadFocusChanged;
  final VoidCallback onEditReview;
  final QrPaymentPreview? qrPreview;
  final Future<void> Function() onPay;
  final Future<void> Function() onRetry;
  final VoidCallback onNewPayment;

  String _paymentErrorMessage() {
    if (paymentCleanupPending) {
      return paymentError.toString().replaceFirst('Exception: ', '');
    }
    final error = paymentError!;
    if (retrying &&
        error is WalletHttpException &&
        error.statusCode >= 400 &&
        error.statusCode < 500) {
      return 'El servidor rechazó este reintento (HTTP ${error.statusCode}): '
          '${error.body}. El intento anterior quedó incierto; se conserva la '
          'clave. Reintenta con la misma clave de idempotencia; no cambies '
          'los datos ni inicies otro pago hasta reconciliar el estado.';
    }
    return retrying
        ? 'No se confirmó el resultado. Reintenta con la misma clave de idempotencia.'
        : error.toString().replaceFirst('Exception: ', '');
  }

  @override
  Widget build(BuildContext context) => Card(
        color: const Color(0xff33264a),
        child: Padding(
          padding: const EdgeInsets.all(16),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text('Paga con QR',
                  style: Theme.of(context).textTheme.titleMedium),
              const SizedBox(height: 8),
              if (!signedIn) ...[
                const Text('Inicia sesión para consultar tus cuentas y pagar con QR.'),
                const SizedBox(height: 8),
                FilledButton.icon(
                  key: const Key('wallet-sign-in'),
                  onPressed: authenticating ? null : onSignIn,
                  icon: authenticating
                      ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.login),
                  label: Text(authenticating ? 'Autenticando…' : 'Iniciar sesión'),
                ),
                if (authError != null) Text(authError.toString(), key: const Key('auth-error')),
              ] else ...[
                Align(
                  alignment: Alignment.centerRight,
                  child: TextButton.icon(
                    key: const Key('wallet-sign-out'),
                    onPressed: paymentLoading ? null : onSignOut,
                    icon: const Icon(Icons.logout),
                    label: const Text('Cerrar sesión'),
                  ),
                ),
                if (accountsLoading)
                  const LinearProgressIndicator(key: Key('accounts-loading')),
              ],
              if (signedIn && accountsError != null)
                Padding(
                  padding: const EdgeInsets.only(top: 8),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        accountsError.toString().replaceFirst('Exception: ', ''),
                        key: const Key('accounts-error'),
                        style: TextStyle(color: Theme.of(context).colorScheme.error),
                      ),
                      TextButton.icon(
                        onPressed: accountsLoading ? null : () => onRetryAccounts(),
                        icon: const Icon(Icons.refresh),
                        label: const Text('Reintentar carga de cuentas'),
                      ),
                    ],
                  ),
                ),
              if (signedIn && accounts.isNotEmpty) ...[
                const SizedBox(height: 8),
                DropdownButtonFormField<WalletPaymentAccount>(
                  key: const Key('account-selector'),
                  initialValue: selectedAccount,
                  isExpanded: true,
                  decoration: const InputDecoration(
                    labelText: 'Cuenta de origen',
                    border: OutlineInputBorder(),
                  ),
                  items: [
                    for (final account in accounts)
                      DropdownMenuItem(
                        value: account,
                        child: Text(
                          '${account.id.length > 4 ? '•••• ${account.id.substring(account.id.length - 4)}' : account.id} · ${account.currency}',
                          overflow: TextOverflow.ellipsis,
                        ),
                      ),
                  ],
                  onChanged: paymentLocked ? null : onAccountChanged,
                ),
                if (selectedAccount != null) ...[
                  const SizedBox(height: 4),
                  Text(
                      'Disponible: \$${(selectedAccount!.availableBalanceMinor / 100).toStringAsFixed(2)} ${selectedAccount!.currency}'),
                ],
              ] else if (signedIn && accountsLoaded &&
                  accounts.isEmpty &&
                  accountsError == null)
                const Padding(
                  padding: EdgeInsets.only(top: 8),
                  child: Text(
                      'No hay cuentas disponibles para esta sesión.'),
                ),
              const SizedBox(height: 12),
              Semantics(
                identifier: 'wallet-qr-payload',
                child: Focus(
                  onFocusChange: onQrPayloadFocusChanged,
                  child: TextField(
                    key: const Key('qr-payload'),
                    onTap: () =>
                        P24AndroidDiagnostics.emit('qr_payload_tap=true'),
                    controller: qrPayloadController,
                    readOnly: paymentLocked || qrPreview != null,
                    onChanged: (_) => onInputChanged(),
                    minLines: 2,
                    maxLines: 4,
                    decoration: const InputDecoration(
                      labelText: 'Payload del QR CholoKey',
                      helperText:
                          'Pega el payload del QR. Este prototipo no abre la cámara.',
                      border: OutlineInputBorder(),
                      alignLabelWithHint: true,
                    ),
                  ),
                ),
              ),
              const SizedBox(height: 8),
              TextField(
                key: const Key('qr-amount'),
                controller: amountController,
                readOnly: paymentLocked || qrPreview?.kind == 'DYNAMIC',
                onChanged: (_) => onInputChanged(),
                keyboardType:
                    const TextInputType.numberWithOptions(decimal: true),
                decoration: const InputDecoration(
                  labelText: 'Importe en USD (solo QR estático)',
                  helperText:
                      'Déjalo vacío si el QR dinámico ya incluye el importe.',
                  border: OutlineInputBorder(),
                ),
              ),
              if (qrPreview != null) ...[
                const SizedBox(height: 12),
                Text('Destinatario verificado: ${qrPreview!.recipient}'),
                Text('Banco: ${qrPreview!.owner}'),
                Text('Moneda verificada: ${qrPreview!.currency}'),
                Text('Tipo: ${qrPreview!.kind == 'DYNAMIC' ? 'Importe fijo' : 'Importe definido por ti'}'),
                if (qrPreview!.amountMinor != null)
                  Text('Importe: ${(qrPreview!.amountMinor! / 100).toStringAsFixed(2)} ${qrPreview!.currency}'),
                if (qrPreview!.reference != null)
                  Text('Referencia: ${qrPreview!.reference}'),
                TextButton.icon(
                  key: const Key('edit-qr-review'),
                  onPressed: paymentLocked ? null : onEditReview,
                  icon: const Icon(Icons.edit),
                  label: const Text('Editar QR o importe'),
                ),
                if (selectedAccount != null)
                  Text('Cuenta de origen: •••• ${selectedAccount!.id.substring(selectedAccount!.id.length - 4)} · ${selectedAccount!.currency}'),
              ],
              if (paymentError != null) ...[
                const SizedBox(height: 8),
                Text(
                  _paymentErrorMessage(),
                  key: const Key('payment-error'),
                  style: TextStyle(color: Theme.of(context).colorScheme.error),
                ),
              ],
              const SizedBox(height: 12),
              if (paymentResult != null)
                _QrPaymentResultCard(
                  result: paymentResult!,
                  cleanupPending: paymentCleanupPending,
                  onRetryCleanup: onRetryPaymentCleanup,
                  onNewPayment: onNewPayment,
                  onRetry: paymentResult!.isRejected || paymentResult!.isCompleted
                      ? null
                      : onRetry,
                )
              else if (qrPreview == null && !retrying)
                SizedBox(
                  width: double.infinity,
                  child: Semantics(
                    identifier: 'wallet-qr-preview',
                    child: FilledButton.icon(
                      key: const Key('preview-qr'),
                      onPressed: !hasClient || !signedIn || accounts.isEmpty || paymentLoading
                          ? null
                          : () {
                              P24AndroidDiagnostics.emit('qr_preview_button_pressed=true');
                              onPreview();
                            },
                      icon: paymentLoading
                          ? const SizedBox(
                              width: 16,
                              height: 16,
                              child: CircularProgressIndicator(strokeWidth: 2))
                          : const Icon(Icons.send),
                      label: Text(paymentLoading ? 'Verificando QR…' : 'Verificar y revisar QR'),
                    ),
                  ),
                )
              else
                SizedBox(
                  width: double.infinity,
                  child: Semantics(
                    identifier: 'wallet-qr-confirm',
                    child: FilledButton.icon(
                      key: const Key('submit-qr-payment'),
                      onPressed: !hasClient || !signedIn || accounts.isEmpty ||
                              paymentLoading || paymentCleanupPending
                          ? null
                          : () => onPay(),
                      icon: const Icon(Icons.send),
                      label: Text(retrying ? 'Reintentar con la misma clave' : 'Confirmar pago'),
                    ),
                  ),
                ),
            ],
          ),
        ),
      );
}

class _QrPaymentResultCard extends StatelessWidget {
  const _QrPaymentResultCard({
    required this.result,
    required this.onNewPayment,
    required this.cleanupPending,
    required this.onRetryCleanup,
    this.onRetry,
  });

  final QrPaymentResult result;
  final VoidCallback onNewPayment;
  final bool cleanupPending;
  final Future<void> Function() onRetryCleanup;
  final VoidCallback? onRetry;

  @override
  Widget build(BuildContext context) => Card(
        key: const Key('qr-payment-result'),
        color: Theme.of(context).colorScheme.primaryContainer,
        child: Padding(
          padding: const EdgeInsets.all(12),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                switch (result.state) {
                  'COMPLETED' when result.isLocalCompleted =>
                    'Pago local completado',
                  'COMPLETED' when result.isCompleted =>
                    'Pago interbancario completado',
                  'PENDING' => 'Pago interbancario pendiente',
                  'UNKNOWN_PENDING_RECONCILIATION' =>
                    'Pago interbancario pendiente de conciliación',
                  'REJECTED' => 'Pago rechazado',
                  'CREATED' => 'Pago creado',
                  'VALIDATING' => 'Pago en validación',
                  'FUNDS_RESERVED' => 'Fondos reservados',
                  'READY_FOR_SETTLEMENT' => 'Listo para liquidación',
                  'SETTLED' => 'Liquidación informada por el banco',
                  'CREDIT_PENDING' => 'Crédito al destinatario pendiente',
                  _ => 'Estado de pago informado por el banco',
                },
                style: const TextStyle(fontWeight: FontWeight.bold),
              ),
              Text('Estado informado por el banco: ${result.state}'),
              Text(
                  'Importe: \$${(result.amountMinor / 100).toStringAsFixed(2)} ${result.currency}'),
              Text('Transferencia: ${result.transferId}'),
              if (result.journalId != null)
                Text('Journal local: ${result.journalId}'),
              if (result.reference != null)
                Text('Referencia: ${result.reference}'),
              Text(
                switch (result.state) {
                  'COMPLETED' when result.isLocalCompleted =>
                    'El banco confirmó el registro local. Esta respuesta HTTP no prueba liquidación interbancaria.',
                  'COMPLETED' when result.isCompleted =>
                    'El banco informó la finalización interbancaria con evidencia de journal.',
                  'UNKNOWN_PENDING_RECONCILIATION' =>
                    'No se conoce el resultado final. No vuelvas a pagar: conserva la misma clave para reconciliar.',
                  'REJECTED' =>
                    'El banco rechazó el pago. Puedes iniciar una nueva solicitud.',
                  'SETTLED' =>
                    'El banco informó SETTLED; esta respuesta HTTP por sí sola no constituye evidencia de liquidación.',
                  'PENDING' ||
                  'CREDIT_PENDING' =>
                    'El pago interbancario sigue pendiente. Esta respuesta HTTP no confirma liquidación.',
                  _ =>
                    'Estado informado por el banco; no se interpreta como liquidación por HTTP.',
                },
              ),
              if (cleanupPending) ...[
                const SizedBox(height: 8),
                const Text(
                  'El estado informado por el banco se conserva. No inicies otro pago hasta limpiar el intento guardado.',
                  key: Key('payment-cleanup-warning'),
                ),
                OutlinedButton(
                  key: const Key('retry-payment-cleanup'),
                  onPressed: onRetryCleanup,
                  child: const Text('Reintentar limpieza segura'),
                ),
              ],
              const SizedBox(height: 8),
              if (onRetry != null)
                OutlinedButton(
                  key: const Key('retry-qr-payment'),
                  onPressed: onRetry,
                  child: const Text('Reintentar con la misma clave'),
                )
              else if (!cleanupPending)
                OutlinedButton(
                  key: const Key('new-qr-payment'),
                  onPressed: onNewPayment,
                  child: const Text('Nuevo pago'),
                ),
            ],
          ),
        ),
      );
}
