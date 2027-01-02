#!/usr/bin/env python3
"""Hide one accepted QR payment response in the isolated P25 fixture."""
import http.client
import json
import re
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from uuid import UUID


class LostResponse(BaseHTTPRequestHandler):
    def do_POST(self):
        marker = Path('/phase/response-hidden')
        if self.path != '/v1/qr/payments':
            self.send_error(404)
            return
        if marker.exists():
            self.send_error(409, 'The single fault was already injected')
            return
        try:
            length = int(self.headers.get('Content-Length', '0'))
            if not 0 < length <= 16_384:
                self.send_error(400, 'Invalid payment body length')
                return
            body = self.rfile.read(length)
            headers = {name: self.headers[name] for name in ('Authorization', 'Content-Type', 'Idempotency-Key')}
            upstream = http.client.HTTPConnection('bank-core', 8080, timeout=6)
            try:
                upstream.request('POST', self.path, body=body, headers=headers)
                response = upstream.getresponse()
                result = json.loads(response.read(16_385))
                if response.status not in (200, 202):
                    self.send_error(502, f'Bank did not accept the payment: HTTP {response.status}')
                    return
                transfer_id = str(UUID(result['transfer_id']))
            finally:
                upstream.close()
        except (OSError, http.client.HTTPException, KeyError, ValueError):
            self.send_error(502, 'No valid upstream payment receipt')
            return

        signal(marker, transfer_id)
        self.send_error(504, 'Fixture withheld the accepted payment response')


QR_INSTRUCTION = re.compile(r'/internal/v1/qr-instructions/([0-9a-f-]{36})/(validating|funds-reserved|ready-for-settlement)')
SETTLEMENT = re.compile(r'/internal/v1/settlements/[0-9a-f-]{36}/(evidence|capture-evidence)')
POST_ROUTES = frozenset(('/internal/v1/qr-instructions', '/internal/v1/qr-instruction-links',
                         '/internal/v1/qr-instruction-terminals/owner'))


def signal(marker, value):
    staging = marker.with_suffix('.tmp')
    staging.write_text(value + '\n', encoding='utf-8')
    staging.replace(marker)


class BeforeSettlement(BaseHTTPRequestHandler):
    def do_GET(self):
        route = SETTLEMENT.fullmatch(self.path)
        if not route or route.group(1) != 'evidence':
            self.send_error(404)
            return
        self.forward()

    def do_POST(self):
        instruction = QR_INSTRUCTION.fullmatch(self.path)
        settlement = SETTLEMENT.fullmatch(self.path)
        if not (instruction or self.path in POST_ROUTES or (settlement and settlement.group(1) == 'capture-evidence')):
            self.send_error(404)
            return
        if instruction and instruction.group(2) == 'ready-for-settlement' and Path('/phase/pause-ready').exists():
            signal(Path('/phase/ready-blocked'), instruction.group(1))
            self.send_error(503, 'Fixture paused readiness before central settlement')
            return
        self.forward()

    def forward(self):
        try:
            length = int(self.headers.get('Content-Length', '0'))
            if not 0 <= length <= 16_384:
                self.send_error(400, 'Invalid QR request body length')
                return
            body = self.rfile.read(length) if length else None
            headers = {name: self.headers[name] for name in ('Authorization', 'Content-Type', 'Accept')
                       if name in self.headers}
            upstream = http.client.HTTPConnection('network', 8080, timeout=1.5)
            try:
                upstream.request(self.command, self.path, body, headers)
                result = upstream.getresponse()
                payload = result.read(32_769)
                if len(payload) > 32_768:
                    self.send_error(502, 'Unexpected Network response size')
                    return
                self.send_response(result.status)
                self.send_header('Content-Type', result.getheader('Content-Type', 'application/json'))
                self.send_header('Content-Length', str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)
            finally:
                upstream.close()
        except (OSError, ValueError, http.client.HTTPException):
            self.send_error(502, 'Network fixture upstream unavailable')


if __name__ == '__main__':
    handler = {'lost-response': LostResponse, 'before-settlement': BeforeSettlement}[sys.argv[1]]
    HTTPServer(('0.0.0.0', 8080), handler).serve_forever()
