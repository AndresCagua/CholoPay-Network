#!/usr/bin/env python3
"""Disposable proxy used only for the Android lost-response acceptance test."""

import importlib.util
import io
import json
import os
from pathlib import Path
from threading import Lock
from urllib.error import HTTPError
from urllib.parse import urlsplit


class LostQrResponse:
    """Hide one committed local payment and verify its exact idempotent replay."""

    def __init__(self, upstream, marker):
        self._upstream = upstream
        self._marker = marker
        self._lock = Lock()
        self._committed = None

    def open(self, request, timeout):
        route = request.get_method(), urlsplit(request.full_url).path
        if route == ('POST', '/v1/wallet/qr/payment-previews'):
            marker = self._marker.with_suffix('.preview')
            try:
                response = self._upstream.open(request, timeout=timeout)
            except HTTPError as error:
                marker.write_text(f'{error.code}\n')
                raise
            except OSError:
                marker.write_text('unavailable\n')
                raise
            marker.write_text(f'{response.status}\n')
            return response
        if route != ('POST', '/v1/wallet/qr/payments'):
            return self._upstream.open(request, timeout=timeout)
        with self._lock:
            key = request.get_header('Idempotency-key')
            attempt = (key, request.data)
            if not key or (self._committed and attempt != self._committed[0]):
                raise RuntimeError('Synthetic QR replay did not match the original request')
            with self._upstream.open(request, timeout=timeout) as response:
                body = response.read()
                status, headers = response.status, response.headers
            result = json.loads(body)
            identity = result.get('transfer_id'), result.get('journal_id')
            complete = status == 200 and result.get('state') == 'COMPLETED' and all(identity)
            if self._committed:
                if not complete or identity != self._committed[1]:
                    raise RuntimeError('Synthetic QR replay did not return the original completed payment')
                self._marker.write_text('same_payment_replayed\n')
            elif complete:
                self._committed = attempt, identity
                self._marker.write_text('committed_response_hidden\n')
                raise TimeoutError('Synthetic loss after the bank committed the payment')
            buffered = io.BytesIO(body)
            buffered.status, buffered.headers = status, headers
            return buffered


def main():
    proxy_path = Path(__file__).resolve().parents[1] / 'wallet-proxy.py'
    spec = importlib.util.spec_from_file_location('wallet_acceptance_proxy', proxy_path)
    proxy = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(proxy)
    origin = urlsplit(proxy.BANK_CORE_URL)
    if proxy.WALLET_PROXY_HOST != '127.0.0.1' or origin.hostname != '127.0.0.1' or origin.scheme != 'http':
        raise SystemExit('Android fault proxy requires loopback on both sides')
    proxy.UPSTREAM = LostQrResponse(proxy.UPSTREAM, Path(os.environ['P24_ANDROID_QR_FAULT_STATUS']))
    proxy.ThreadingHTTPServer((proxy.WALLET_PROXY_HOST, proxy.WALLET_PROXY_PORT), proxy.ProxyHandler).serve_forever()


if __name__ == '__main__':
    main()
