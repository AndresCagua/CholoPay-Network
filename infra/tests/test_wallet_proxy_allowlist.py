import importlib.util
import threading
import unittest
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class Upstream(BaseHTTPRequestHandler):
    requests = []
    authorizations = []

    def do_GET(self):
        self.respond()

    def do_POST(self):
        self.respond()

    def respond(self):
        Upstream.requests.append((self.command, self.path))
        Upstream.authorizations.append(self.headers.get('Authorization'))
        length = int(self.headers.get('Content-Length', '0'))
        if length:
            self.rfile.read(length)
        if self.path == '/v1/wallet/accounts?redirect=1':
            self.send_response(302)
            self.send_header('Location', '/internal/v1/bank-identity')
            self.end_headers()
            return
        self.send_response(200)
        self.end_headers()
        self.wfile.write(b'upstream')

    def log_message(self, *args):
        pass


class WalletProxyAllowlistTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.upstream = ThreadingHTTPServer(('127.0.0.1', 0), Upstream)
        threading.Thread(target=cls.upstream.serve_forever, daemon=True).start()
        spec = importlib.util.spec_from_file_location('wallet_proxy_allowlist', ROOT / 'wallet-proxy.py')
        cls.proxy = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(cls.proxy)
        cls.proxy.BANK_CORE_URL = 'http://127.0.0.1:' + str(cls.upstream.server_port)
        cls.server = ThreadingHTTPServer(('127.0.0.1', 0), cls.proxy.ProxyHandler)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.upstream.shutdown()
        cls.upstream.server_close()

    def request(self, method, path, body=None, headers=None):
        connection = HTTPConnection('127.0.0.1', self.server.server_port, timeout=5)
        try:
            connection.request(method, path, body=body, headers=headers or {})
            response = connection.getresponse()
            result = (response.status, response.read())
            return result
        finally:
            connection.close()

    def test_rejects_owner_internal_and_encoded_traversal_before_forwarding(self):
        for path in ('/api/v1/qr/owner-claims', '/api/v1/qr/owner-previews',
                     '/api/v1/internal/v1/customer-identity-bindings',
                     '/api/v1/%2e%2e/internal/v1/customer-identity-bindings',
                     '/api/v1/%252e%252e/internal/v1/bank-identity', '/api/v1/accounts%2f..%2finternal',
                     '/api/v1//internal/v1/bank-identity', '/api/v1/./accounts',
                     '/api/v1/qr/reservations/00000000-0000-4000-8000-000000000001/capture'):
            with self.subTest(path=path):
                Upstream.requests.clear()
                status, _ = self.request('POST', path, b'{}')
                self.assertEqual(404, status)
                self.assertEqual([], Upstream.requests)

    def test_rejects_wrong_method_before_forwarding(self):
        Upstream.requests.clear()
        status, _ = self.request('POST', '/api/v1/wallet/accounts', b'{}')
        self.assertEqual(404, status)
        self.assertEqual([], Upstream.requests)

    def test_rejects_rewrite_and_method_override_headers(self):
        for header in ('X-HTTP-Method-Override', 'X-Original-URL', 'X-Rewrite-URL'):
            with self.subTest(header=header):
                Upstream.requests.clear()
                status, _ = self.request('GET', '/api/v1/wallet/accounts', headers={header: '/internal/v1/bank-identity'})
                self.assertEqual(404, status)
                self.assertEqual([], Upstream.requests)

    def test_forwards_only_get_to_wallet_session_with_customer_authorization(self):
        path = '/api/v1/wallet/session'
        headers = {'Authorization': 'Bearer fixture-token'}
        Upstream.requests.clear()
        Upstream.authorizations.clear()
        self.assertEqual(404, self.request('POST', path, b'{}', headers)[0])
        self.assertEqual([], Upstream.requests)
        self.assertEqual((200, b'upstream'), self.request('GET', path, headers=headers))
        self.assertEqual([('GET', '/v1/wallet/session')], Upstream.requests)
        self.assertEqual(['Bearer fixture-token'], Upstream.authorizations)

    def test_preserves_authorized_wallet_account_route(self):
        Upstream.requests.clear()
        Upstream.authorizations.clear()
        status, body = self.request('GET', '/api/v1/wallet/accounts', headers={'Authorization': 'Bearer fixture-token'})
        self.assertEqual((200, b'upstream'), (status, body))
        self.assertEqual([('GET', '/v1/wallet/accounts')], Upstream.requests)
        self.assertEqual(['Bearer fixture-token'], Upstream.authorizations)

    def test_forwards_only_post_to_wallet_preview_with_customer_authorization(self):
        path = '/api/v1/wallet/qr/payment-previews'
        Upstream.requests.clear()
        Upstream.authorizations.clear()
        headers = {'Authorization': 'Bearer fixture-token'}
        self.assertEqual(404, self.request('GET', path, headers=headers)[0])
        self.assertEqual([], Upstream.requests)
        self.assertEqual((200, b'upstream'), self.request('POST', path, b'{}', headers))
        self.assertEqual([('POST', '/v1/wallet/qr/payment-previews')], Upstream.requests)
        self.assertEqual(['Bearer fixture-token'], Upstream.authorizations)

    def test_never_follows_upstream_redirect_into_internal_route(self):
        Upstream.requests.clear()
        status, _ = self.request('GET', '/api/v1/wallet/accounts?redirect=1',
                                 headers={'Authorization': 'Bearer fixture-token'})
        self.assertEqual(302, status)
        self.assertEqual([('GET', '/v1/wallet/accounts?redirect=1')], Upstream.requests)

    def test_rejects_duplicate_authorization_before_forwarding(self):
        Upstream.requests.clear()
        connection = HTTPConnection('127.0.0.1', self.server.server_port, timeout=5)
        try:
            connection.putrequest('GET', '/api/v1/wallet/accounts')
            connection.putheader('Authorization', 'Bearer fixture-one')
            connection.putheader('Authorization', 'Bearer fixture-two')
            connection.endheaders()
            response = connection.getresponse()
            self.assertEqual(404, response.status)
            response.read()
        finally:
            connection.close()
        self.assertEqual([], Upstream.requests)

    def test_preserves_explicit_customer_routes_with_query(self):
        account = '00000000-0000-4000-8000-000000000032'
        for path in (f'/api/v1/accounts/{account}/balance', f'/api/v1/accounts/{account}/movements',
                     f'/api/v1/accounts/{account}/transfers', f'/api/v1/accounts/{account}/journals',
                     f'/api/v1/accounts/{account}/journals/export'):
            with self.subTest(path=path):
                Upstream.requests.clear()
                status, body = self.request('GET', path + '?limit=10')
                self.assertEqual((200, b'upstream'), (status, body))
                self.assertEqual([('GET', path[4:] + '?limit=10')], Upstream.requests)
        for path in ('/api/v1/qr/verify', '/api/v1/wallet/qr/payments', '/api/v1/transfers'):
            with self.subTest(path=path):
                Upstream.requests.clear()
                status, body = self.request('POST', path, b'{}')
                self.assertEqual((200, b'upstream'), (status, body))
                self.assertEqual([('POST', path[4:])], Upstream.requests)

    def test_preserves_legacy_wallet_payment_route(self):
        Upstream.requests.clear()
        status, body = self.request('POST', '/api/v1/qr/payments', b'{}')
        self.assertEqual((200, b'upstream'), (status, body))
        self.assertEqual([('POST', '/v1/qr/payments')], Upstream.requests)


if __name__ == '__main__':
    unittest.main()
