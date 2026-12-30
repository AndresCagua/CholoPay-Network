#!/usr/bin/env python3
"""Simple proxy for wallet API - rewrites /api/v1/* to bank-core endpoints."""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
import re
import urllib.parse
import urllib.request

WALLET_PROXY_HOST = os.environ.get("WALLET_PROXY_HOST", "127.0.0.1")
WALLET_PROXY_PORT = int(os.environ.get("WALLET_PROXY_PORT", "3000"))
BANK_CORE_URL = os.environ.get("WALLET_BANK_CORE_URL", "http://127.0.0.1:8081").rstrip("/")

# Explicit customer routes only; administrative and QR-owner operations never pass.
EXACT_ROUTES = {
    ("GET", "/api/v1/accounts"),
    ("GET", "/api/v1/wallet/accounts"),
    ("GET", "/api/v1/wallet/session"),
    ("POST", "/api/v1/qr/verify"),
    ("POST", "/api/v1/qr/payments"),
    ("POST", "/api/v1/wallet/qr/payment-previews"),
    ("POST", "/api/v1/wallet/qr/payments"),
    ("POST", "/api/v1/transfers"),
}
ACCOUNT_READ = re.compile(
    r"/api/v1/accounts/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
    r"/(?:balance|movements|transfers|journals(?:/export)?)"
)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


UPSTREAM = urllib.request.build_opener(NoRedirect())

class ProxyHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        self.proxy_request()

    def do_POST(self):
        self.proxy_request()

    def proxy_request(self):
        try:
            parsed = urllib.parse.urlsplit(self.path)
        except ValueError:
            self.send_error(404, "Not Found")
            return
        path = parsed.path
        allowed = (self.command, path) in EXACT_ROUTES or (
            self.command == "GET" and ACCOUNT_READ.fullmatch(path) is not None
        )
        # Never forward ambiguous encodings, absolute URLs, duplicate credentials,
        # or rewrite/override headers to the upstream application.
        forbidden_headers = ("X-HTTP-Method-Override", "X-Original-URL", "X-Rewrite-URL")
        if (not allowed or parsed.scheme or parsed.netloc or parsed.fragment or "%" in path
                or any(self.headers.get_all(header) for header in forbidden_headers)
                or any(len(self.headers.get_all(header, [])) > 1 for header in ("Authorization", "Idempotency-Key"))):
            self.send_error(404, "Not Found")
            return
        target_path = "/v1/" + path[8:]
        if parsed.query:
            target_path += "?" + parsed.query
        target_url = f"{BANK_CORE_URL}{target_path}"
        print(f"Proxying {self.command} {path}")

        try:
            # Read request body for POST
            content_length = int(self.headers.get('Content-Length', 0))
            body = self.rfile.read(content_length) if content_length > 0 else None

            # Prepare request
            req = urllib.request.Request(target_url, data=body, method=self.command)

            # Copy headers
            for header, value in self.headers.items():
                if header.lower() not in ['host', 'content-length']:
                    req.add_header(header, value)

            # Make request
            with UPSTREAM.open(req, timeout=10) as response:
                # Send response
                self.send_response(response.status)
                for header, value in response.headers.items():
                    if header.lower() not in ['connection', 'transfer-encoding']:
                        self.send_header(header, value)
                self.end_headers()

                # Send body
                self.wfile.write(response.read())

        except urllib.error.HTTPError as e:
            self.send_response(e.code)
            self.end_headers()
            if e.fp:
                self.wfile.write(e.fp.read())
        except Exception:
            print("Proxy upstream unavailable")
            self.send_error(502, "Bad Gateway")

    def log_message(self, format, *args):
        # Do not log the request target, which may contain credentials even on rejected paths.
        print(f"[{self.address_string()}] {self.command} request")

if __name__ == "__main__":
    server = ThreadingHTTPServer((WALLET_PROXY_HOST, WALLET_PROXY_PORT), ProxyHandler)
    print(f"Wallet proxy running on http://{WALLET_PROXY_HOST}:{WALLET_PROXY_PORT} -> {BANK_CORE_URL}")
    server.serve_forever()
