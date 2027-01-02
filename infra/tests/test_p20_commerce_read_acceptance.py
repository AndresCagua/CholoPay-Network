import contextlib
import io
import json
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import p20_commerce_read_acceptance as probe


class Fixture(BaseHTTPRequestHandler):
    orders = []
    carts = {}
    replays = {}
    token = "fixture-secret"
    mutate_on_denial = False
    export_denial_error = "unauthorized"

    def respond(self, status, body, content_type="application/json", headers=None):
        raw = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", "0")) or 0) or b"{}")
        if self.path == "/v1/carts":
            cart = {"id": f"cart-fixture-{len(self.carts) + 1}", "items": []}
            self.carts[cart["id"]] = cart
            self.respond(201, cart)
            return
        if self.path.endswith("/items"):
            cart_id = self.path.split("/")[3]
            self.carts[cart_id]["items"] = [body]
            self.respond(200, self.carts[cart_id])
            return
        if self.path in ("/v1/checkout", "/v1/orders"):
            key = self.headers.get("Idempotency-Key")
            if key in self.replays:
                self.respond(200, self.replays[key])
                return
            order = {"id": f"ord-fixture-{len(self.orders) + 1}", "cart_id": body["cart_id"], "status": "created", "total_minor": 650, "currency": "USD"}
            self.orders.append(order)
            if self.path == "/v1/checkout":
                result = {"id": "co-fixture", "order": order, "payment_status": "pending"}
            else:
                result = order
            self.replays[key] = result
            self.respond(201, result)
            return
        self.respond(404, {"error": "not_found"})

    def do_GET(self):
        if self.path.startswith("/v1/orders"):
            if self.headers.get("Authorization") != f"Bearer {self.token}":
                if self.mutate_on_denial and self.orders:
                    self.orders[0]["total_minor"] = 0
                error = self.export_denial_error if self.path == "/v1/orders/export" else "unauthorized"
                self.respond(401, {"error": error, "message": "denied"})
                return
            if self.path == "/v1/orders/export":
                rows = ["id,cart_id,status,total_minor,currency"]
                rows.extend(f"{o['id']},{o['cart_id']},{o['status']},{o['total_minor']},{o['currency']}" for o in self.orders)
                self.respond(200, ("\n".join(rows) + "\n").encode(), "text/csv", {"X-Has-More": "false"})
                return
            query = self.path.split("?", 1)[1] if "?" in self.path else ""
            params = dict(part.split("=", 1) for part in query.split("&") if "=" in part)
            try:
                limit_value = int(params.get("limit", "50"))
                offset_value = int(params.get("offset", "0"))
            except ValueError:
                self.respond(400, {"error": "invalid_offset", "message": "offset must be a non-negative integer"})
                return
            if not 1 <= limit_value <= 100:
                self.respond(400, {"error": "invalid_limit", "message": "limit must be between 1 and 100"})
                return
            if offset_value < 0:
                self.respond(400, {"error": "invalid_offset", "message": "offset must be a non-negative integer"})
                return
            limit, offset = limit_value, offset_value
            page = self.orders[offset:offset + limit]
            more = offset + len(page) < len(self.orders)
            self.respond(200, {"items": page, "has_more": more, "next_offset": offset + len(page) if more else None})
            return
        self.respond(404, {"error": "not_found"})

    def log_message(self, *args):
        pass


class ProbeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        Fixture.orders = []
        Fixture.carts = {}
        Fixture.replays = {}
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), Fixture)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base = f"http://127.0.0.1:{cls.server.server_port}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join(timeout=2)

    def setUp(self):
        Fixture.orders.clear()
        Fixture.carts.clear()
        Fixture.replays.clear()
        Fixture.mutate_on_denial = False
        Fixture.export_denial_error = "unauthorized"

    def test_probe_emits_distinct_success_markers_and_checks_contract(self):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            probe.run(self.base, Fixture.token)
        markers = output.getvalue().splitlines()
        self.assertEqual(markers, [
            "P20 READ AUTHORIZATION PASS",
            "P20 READ PAGINATION PASS",
            "P20 READ REPLAY AND CSV PASS",
        ])
        self.assertNotIn(Fixture.token, output.getvalue())

    def test_probe_detects_mutation_even_when_denial_returns_401(self):
        Fixture.mutate_on_denial = True
        with contextlib.redirect_stdout(io.StringIO()) as output:
            with self.assertRaisesRegex(probe.ProbeFailure, "changed order state"):
                probe.run(self.base, Fixture.token)
        self.assertEqual(output.getvalue(), "")

    def test_probe_rejects_wrong_csv_denial_contract(self):
        Fixture.export_denial_error = "unexpected_error"
        with contextlib.redirect_stdout(io.StringIO()) as output:
            with self.assertRaisesRegex(probe.ProbeFailure, "CSV export must reject"):
                probe.run(self.base, Fixture.token)
        self.assertEqual(output.getvalue(), "")

    def test_probe_rejects_unexpected_read_auth_without_leaking_token(self):
        with self.assertRaises(probe.ProbeFailure):
            probe.run(self.base, "wrong-fixture-token")


if __name__ == "__main__":
    unittest.main()
