#!/usr/bin/env python3
"""Simple proxy for wallet API - rewrites /api/v1/* to bank-core endpoints."""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
import urllib.parse
import urllib.request

WALLET_PROXY_HOST = os.environ.get("WALLET_PROXY_HOST", "127.0.0.1")
WALLET_PROXY_PORT = int(os.environ.get("WALLET_PROXY_PORT", "3000"))
BANK_CORE_URL = os.environ.get("WALLET_BANK_CORE_URL", "http://127.0.0.1:8081").rstrip("/")

class ProxyHandler(BaseHTTPRequestHandler):
    def do_GET(self):
        self.proxy_request()

    def do_POST(self):
        self.proxy_request()

    def proxy_request(self):
        # Rewrite /api/v1/* to /v1/*
        if self.path.startswith("/api/v1/"):
            target_path = "/v1/" + self.path[8:]  # Replace /api/v1/ with /v1/
        else:
            self.send_error(404, "Not Found")
            return

        target_url = f"{BANK_CORE_URL}{target_path}"
        print(f"Proxying {self.path} -> {target_url}")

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
            with urllib.request.urlopen(req, timeout=10) as response:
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
        except Exception as e:
            print(f"Proxy error: {e}")
            self.send_error(502, f"Bad Gateway: {str(e)}")

    def log_message(self, format, *args):
        print(f"[{self.address_string()}] {format % args}")

if __name__ == "__main__":
    server = ThreadingHTTPServer((WALLET_PROXY_HOST, WALLET_PROXY_PORT), ProxyHandler)
    print(f"Wallet proxy running on http://{WALLET_PROXY_HOST}:{WALLET_PROXY_PORT} -> {BANK_CORE_URL}")
    server.serve_forever()
