import 'dart:developer' as developer;

import 'package:flutter/material.dart';
import 'cholokey_payment_client.dart';
import 'wallet_auth_client.dart';
import 'obligations_client.dart';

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
  });

  final ObligationsClient obligationsClient;
  final CholoKeyPaymentsClient? choloKeyPaymentsClient;
  final WalletAuthClient? walletAuthClient;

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
  });

  final ObligationsClient obligationsClient;
  final CholoKeyPaymentsClient? choloKeyPaymentsClient;
  final WalletAuthClient? walletAuthClient;

  @override
  State<WalletShell> createState() => _WalletShellState();
}

class _WalletShellState extends State<WalletShell> {
  final TextEditingController _qrPayloadController = TextEditingController();
  String? _accessToken;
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
  String? pendingIdempotencyKey;
  bool _uncertainPaymentAttempt = false;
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
    final auth = widget.walletAuthClient;
    if (auth == null || _authenticating) return;
    setState(() { _authenticating = true; _authError = null; });
    try {
      final token = await auth.signIn();
      if (!mounted) return;
      if (token == null || token.isEmpty) {
        setState(() { _authenticating = false; });
        return;
      }
      setState(() { _accessToken = token; _authenticating = false; });
      await _loadAccounts();
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _authenticating = false;
        _authError = 'No se pudo iniciar sesión. Inténtalo de nuevo.';
      });
    }
  }

  Future<void> _signOut() async {
    final auth = widget.walletAuthClient;
    ++_accountsRequestGeneration;
    setState(() {
      _accessToken = null;
      _retryToken = null;
      _retryAccountId = null;
      _retryPayload = null;
      _retryAmountMinor = null;
      pendingIdempotencyKey = null;
      paymentResult = null;
      paymentError = null;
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
    setState(() {
      accountsLoading = true;
      accountsLoaded = false;
      accountsError = null;
      paymentResult = null;
      paymentError = null;
      sourceAccounts = const [];
      selectedAccount = null;
    });
    try {
      final result = await client.fetchAccounts(customerToken: token);
      if (!mounted || requestGeneration != _accountsRequestGeneration) return;
      setState(() {
        sourceAccounts = result;
        selectedAccount = result.isEmpty ? null : result.first;
        accountsLoading = false;
        accountsLoaded = true;
      });
    } catch (error) {
      if (error is WalletHttpException && error.statusCode == 401) {
        try {
          final refreshed = await widget.walletAuthClient?.refreshAccessToken();
          if (refreshed != null && refreshed.isNotEmpty && mounted &&
              requestGeneration == _accountsRequestGeneration) {
            setState(() => _accessToken = refreshed);
            try {
              final result = await client.fetchAccounts(customerToken: refreshed);
              if (!mounted || requestGeneration != _accountsRequestGeneration) return;
              setState(() {
                sourceAccounts = result;
                selectedAccount = result.isEmpty ? null : result.first;
                accountsLoading = false;
                accountsLoaded = true;
              });
              return;
            } catch (retryError) {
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

  Future<void> _payQr() async {
    final client = widget.choloKeyPaymentsClient;
    if (client == null || paymentLoading || paymentResult != null) return;

    late final String token;
    late final String accountId;
    late final String payload;
    late final int? amountMinor;
    final isRetry = pendingIdempotencyKey != null;
    if (isRetry) {
      token = _retryToken!;
      accountId = _retryAccountId!;
      payload = _retryPayload!;
      amountMinor = _retryAmountMinor;
    } else {
      token = _accessToken ?? '';
      accountId = selectedAccount?.id ?? '';
      payload = _qrPayloadController.text.trim();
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
      _retryToken = token;
      _retryAccountId = accountId;
      _retryPayload = payload;
      _retryAmountMinor = amountMinor;
      pendingIdempotencyKey =
          'wallet-qr-${DateTime.now().toUtc().microsecondsSinceEpoch}';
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
      final uncertainResult = result.isUnknownPendingReconciliation;
      setState(() {
        paymentResult = result;
        paymentLoading = false;
        if (uncertainResult) {
          // Keep the original identity and request draft available for
          // reconciliation. UNKNOWN is not a terminal settlement result.
          _uncertainPaymentAttempt = true;
        } else {
          pendingIdempotencyKey = null;
          _uncertainPaymentAttempt = false;
          _clearRetryDraft();
        }
      });
    } catch (error) {
      final httpStatus = error is WalletHttpException ? error.statusCode : null;
      final definitiveRejection =
          httpStatus != null && httpStatus >= 400 && httpStatus < 500;
      final keyWillBeRetained =
          !definitiveRejection || _uncertainPaymentAttempt;
      developer.log(
        'event=attempt_error errorType=${error.runtimeType} '
        'httpStatus=${httpStatus ?? 'none'} definitiveRejection=$definitiveRejection '
        'previouslyUncertain=$_uncertainPaymentAttempt keyRetainedForRetry=$keyWillBeRetained '
        'idempotencyKey=$idempotencyKey',
        name: 'CholoPayWallet.payment',
      );
      if (!mounted) return;
      setState(() {
        paymentError = error;
        paymentLoading = false;
        if (definitiveRejection && !_uncertainPaymentAttempt) {
          pendingIdempotencyKey = null;
          _clearRetryDraft();
        } else if (!definitiveRejection) {
          _uncertainPaymentAttempt = true;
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
    setState(() {
      paymentResult = null;
      paymentError = null;
      pendingIdempotencyKey = null;
      _uncertainPaymentAttempt = false;
      _clearRetryDraft();
      _qrPayloadController.clear();
      _amountController.clear();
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
        pendingIdempotencyKey != null ||
        paymentResult != null;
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
            hasClient: widget.choloKeyPaymentsClient != null,
            retrying: pendingIdempotencyKey != null,
            onAccountChanged: (account) =>
                setState(() => selectedAccount = account),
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
    required this.hasClient,
    required this.retrying,
    required this.onAccountChanged,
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
  final bool hasClient;
  final bool retrying;
  final ValueChanged<WalletPaymentAccount?> onAccountChanged;
  final Future<void> Function() onPay;
  final Future<void> Function() onRetry;
  final VoidCallback onNewPayment;

  String _paymentErrorMessage() {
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
                    onPressed: paymentLocked ? null : onSignOut,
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
              TextField(
                key: const Key('qr-payload'),
                controller: qrPayloadController,
                readOnly: paymentLocked,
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
              const SizedBox(height: 8),
              TextField(
                key: const Key('qr-amount'),
                controller: amountController,
                readOnly: paymentLocked,
                keyboardType:
                    const TextInputType.numberWithOptions(decimal: true),
                decoration: const InputDecoration(
                  labelText: 'Importe en USD (solo QR estático)',
                  helperText:
                      'Déjalo vacío si el QR dinámico ya incluye el importe.',
                  border: OutlineInputBorder(),
                ),
              ),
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
                  onNewPayment: onNewPayment,
                  onRetry: paymentResult!.isUnknownPendingReconciliation
                      ? onRetry
                      : null,
                )
              else
                SizedBox(
                  width: double.infinity,
                  child: FilledButton.icon(
                    key: const Key('submit-qr-payment'),
                    onPressed: !hasClient || !signedIn || accounts.isEmpty || paymentLoading
                        ? null
                        : () => onPay(),
                    icon: paymentLoading
                        ? const SizedBox(
                            width: 16,
                            height: 16,
                            child: CircularProgressIndicator(strokeWidth: 2))
                        : const Icon(Icons.send),
                    label: Text(retrying
                        ? 'Reintentar con la misma clave'
                        : 'Pagar QR'),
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
    this.onRetry,
  });

  final QrPaymentResult result;
  final VoidCallback onNewPayment;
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
              const SizedBox(height: 8),
              if (onRetry != null)
                OutlinedButton(
                  key: const Key('retry-qr-payment'),
                  onPressed: onRetry,
                  child: const Text('Reintentar con la misma clave'),
                )
              else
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
