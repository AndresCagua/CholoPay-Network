import json
import os
import threading
import unittest
from http.server import BaseHTTPRequestHandler
from urllib.error import HTTPError
from urllib.request import Request, urlopen

import app


class Gateway429Handler(BaseHTTPRequestHandler):
    responses = []

    def do_POST(self):  # noqa: N802
        status, body, retry_after = self.responses.pop(0)
        encoded = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        if retry_after:
            self.send_header("Retry-After", retry_after)
        self.send_header("Content-Length", str(len(encoded)))
        self.end_headers()
        self.wfile.write(encoded)

    def log_message(self, format, *args):
        pass


class CommerceFlowTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        app.STORE = app.CommerceStore()
        cls.server = app.ThreadingHTTPServer(("127.0.0.1", 0), app.CommerceHandler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base = f"http://127.0.0.1:{cls.server.server_port}"

    def setUp(self):
        os.environ["COMMERCE_READ_TOKEN"] = "commerce-local-read-token"
        app.STORE = app.CommerceStore()
        app.GATEWAY_URL = ""
        app.GATEWAY_ADAPTER = "synthetic"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join(timeout=2)

    def request_with_headers(self, method, path, body=None, headers=None):
        data = json.dumps(body).encode() if body is not None else None
        request = Request(self.base + path, data=data, method=method, headers={"Content-Type": "application/json", **(headers or {})})
        def decode(response):
            raw = response.read()
            return raw.decode() if response.headers.get_content_type() == "text/csv" else json.loads(raw)
        try:
            with urlopen(request) as response:
                return response.status, dict(response.headers), decode(response)
        except HTTPError as error:
            raw = error.read()
            return error.code, dict(error.headers), raw.decode() if error.headers.get_content_type() == "text/csv" else json.loads(raw)

    def request(self, method, path, body=None, headers=None):
        status, _, body = self.request_with_headers(method, path, body, headers)
        return status, body

    def gateway_stub(self, responses):
        Gateway429Handler.responses = list(responses)
        server = app.ThreadingHTTPServer(("127.0.0.1", 0), Gateway429Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(server.shutdown)
        self.addCleanup(server.server_close)
        self.addCleanup(thread.join, 2)
        self.addCleanup(setattr, app, "GATEWAY_URL", "")
        self.addCleanup(setattr, app, "GATEWAY_ADAPTER", "synthetic")
        app.GATEWAY_URL = f"http://127.0.0.1:{server.server_port}"
        app.GATEWAY_ADAPTER = "http"
        return server

    def test_catalog_cart_order_inventory_flow_is_observable(self):
        status, catalog = self.request("GET", "/v1/catalog")
        self.assertEqual(status, 200)
        self.assertEqual({item["sku"] for item in catalog["items"]}, {"demo-coffee", "demo-mug"})

        status, cart = self.request("POST", "/v1/carts", {})
        self.assertEqual(status, 201)
        cart_id = cart["id"]
        status, cart = self.request("POST", f"/v1/carts/{cart_id}/items", {"sku": "demo-coffee", "quantity": 2})
        self.assertEqual(status, 200)
        self.assertEqual(cart["items"], [{"sku": "demo-coffee", "quantity": 2}])

        status, before = self.request("GET", "/v1/inventory")
        self.assertEqual(before["items"]["demo-coffee"], 10)
        status, order = self.request("POST", "/v1/orders", {"cart_id": cart_id}, {"Idempotency-Key": "order-flow-1"})
        self.assertEqual(status, 201)
        self.assertEqual(order["total_minor"], 1300)
        self.assertEqual(order["status"], "created")

        status, after = self.request("GET", "/v1/inventory")
        self.assertEqual(status, 200)
        self.assertEqual(after["items"]["demo-coffee"], 8)
        status, fetched = self.request("GET", f"/v1/orders/{order['id']}")
        self.assertEqual(status, 200)
        self.assertEqual(fetched, order)

    def test_order_idempotency_does_not_decrement_inventory_twice(self):
        _, cart = self.request("POST", "/v1/carts", {})
        self.request("POST", f"/v1/carts/{cart['id']}/items", {"sku": "demo-mug", "quantity": 1})
        first_status, first = self.request("POST", "/v1/orders", {"cart_id": cart["id"]}, {"Idempotency-Key": "same-order"})
        second_status, second = self.request("POST", "/v1/orders", {"cart_id": cart["id"]}, {"Idempotency-Key": "same-order"})
        self.assertEqual(first_status, 201)
        self.assertEqual(second_status, 200)
        self.assertEqual(second, first)
        _, inventory = self.request("GET", "/v1/inventory")
        self.assertEqual(inventory["items"]["demo-mug"], 4)

    def test_checkout_exposes_pending_then_succeeded_without_redirect_proof(self):
        app.GATEWAY_ADAPTER = "synthetic"
        _, cart = self.request("POST", "/v1/carts", {})
        self.request("POST", f"/v1/carts/{cart['id']}/items", {"sku": "demo-coffee", "quantity": 1})
        status, checkout = self.request("POST", "/v1/checkout", {"cart_id": cart["id"]}, {"Idempotency-Key": "checkout-1"})
        self.assertEqual(status, 201)
        self.assertEqual(checkout["payment_status"], "pending")
        self.assertEqual(checkout["order"]["status"], "created")
        self.assertNotIn("redirect", checkout)
        status, succeeded = self.request("POST", f"/v1/checkouts/{checkout['id']}/confirm", {}, {"Idempotency-Key": "checkout-confirm-1"})
        self.assertEqual(status, 200)
        self.assertEqual(succeeded["payment_status"], "succeeded")
        status, replay = self.request("POST", f"/v1/checkouts/{checkout['id']}/confirm", {}, {"Idempotency-Key": "checkout-confirm-1"})
        self.assertEqual(status, 200)
        self.assertEqual(replay, succeeded)

    def test_http_gateway_429_en_checkout_conserva_idempotencia_y_reintento(self):
        _, cart = self.request("POST", "/v1/carts", {})
        self.request("POST", f"/v1/carts/{cart['id']}/items", {"sku": "demo-coffee", "quantity": 1})
        self.gateway_stub([
            (429, {"error": "rate_limited", "message": "Espere antes de reintentar"}, "7"),
            (201, {"id": "pi_http_1", "status": "requires_confirmation"}, ""),
        ])

        status, headers, error = self.request_with_headers("POST", "/v1/checkout", {"cart_id": cart["id"]}, {"Idempotency-Key": "http-checkout-429"})
        self.assertEqual(status, 429)
        self.assertEqual(headers.get("Retry-After"), "7")
        self.assertEqual(error, {"error": "rate_limited", "message": "Espere antes de reintentar"})
        _, inventory = self.request("GET", "/v1/inventory")
        self.assertEqual(inventory["items"]["demo-coffee"], 9)

        status, checkout = self.request("POST", "/v1/checkout", {"cart_id": cart["id"]}, {"Idempotency-Key": "http-checkout-429"})
        self.assertEqual(status, 201)
        self.assertEqual(checkout["payment_intent_id"], "pi_http_1")
        status, replay = self.request("POST", "/v1/checkout", {"cart_id": cart["id"]}, {"Idempotency-Key": "http-checkout-429"})
        self.assertEqual(status, 200)
        self.assertEqual(replay, checkout)

    def test_http_gateway_429_en_confirmacion_conserva_checkout(self):
        _, cart = self.request("POST", "/v1/carts", {})
        self.request("POST", f"/v1/carts/{cart['id']}/items", {"sku": "demo-mug", "quantity": 1})
        self.gateway_stub([
            (201, {"id": "pi_http_2", "status": "requires_confirmation"}, ""),
            (429, {"error": "rate_limited", "message": "Confirme más tarde"}, "11"),
            (200, {"id": "pi_http_2", "status": "succeeded"}, ""),
        ])
        _, checkout = self.request("POST", "/v1/checkout", {"cart_id": cart["id"]}, {"Idempotency-Key": "http-confirm-create"})

        status, headers, error = self.request_with_headers("POST", f"/v1/checkouts/{checkout['id']}/confirm", {}, {"Idempotency-Key": "http-confirm-429"})
        self.assertEqual(status, 429)
        self.assertEqual(headers.get("Retry-After"), "11")
        self.assertEqual(error["error"], "rate_limited")
        status, confirmed = self.request("POST", f"/v1/checkouts/{checkout['id']}/confirm", {}, {"Idempotency-Key": "http-confirm-429"})
        self.assertEqual(status, 200)
        self.assertEqual(confirmed["payment_status"], "succeeded")

    def test_http_gateway_429_normaliza_cuerpo_y_reject_after_invalidos(self):
        _, cart = self.request("POST", "/v1/carts", {})
        self.request("POST", f"/v1/carts/{cart['id']}/items", {"sku": "demo-coffee", "quantity": 1})
        self.gateway_stub([(429, ["respuesta invalida"], "no-entero")])

        status, headers, error = self.request_with_headers("POST", "/v1/checkout", {"cart_id": cart["id"]}, {"Idempotency-Key": "http-invalid-429"})
        self.assertEqual(status, 429)
        self.assertEqual(error, {"error": "rate_limited", "message": "La pasarela limitó temporalmente la mutación"})
        self.assertNotIn("Retry-After", headers)

    def test_checkout_rejects_conflicting_idempotency_reuse(self):
        app.GATEWAY_ADAPTER = "synthetic"
        _, first_cart = self.request("POST", "/v1/carts", {})
        self.request("POST", f"/v1/carts/{first_cart['id']}/items", {"sku": "demo-mug", "quantity": 1})
        self.assertEqual(self.request("POST", "/v1/checkout", {"cart_id": first_cart["id"]}, {"Idempotency-Key": "checkout-conflict"})[0], 201)
        _, second_cart = self.request("POST", "/v1/carts", {})
        self.request("POST", f"/v1/carts/{second_cart['id']}/items", {"sku": "demo-coffee", "quantity": 1})
        status, error = self.request("POST", "/v1/checkout", {"cart_id": second_cart["id"]}, {"Idempotency-Key": "checkout-conflict"})
        self.assertEqual(status, 409)
        self.assertEqual(error["error"], "idempotency_key_payload_mismatch")

    def test_configured_database_startup_failure_does_not_mark_store_loaded(self):
        original = app.CommerceStore._connect
        app.CommerceStore._connect = lambda self: None
        try:
            with self.assertRaises(RuntimeError):
                app.CommerceStore.__new__(app.CommerceStore)
                store = app.CommerceStore.__new__(app.CommerceStore)
                store._lock = threading.RLock()
                store.db_url = "postgresql://unavailable"
                store.inventory = {"demo-coffee": 10, "demo-mug": 5}
                store.carts = {}
                store.orders = {}
                store.order_keys = {}
                store.checkouts = {}
                store.checkout_keys = {}
                store._loaded = False
                store._load()
            self.assertFalse(store._loaded)
        finally:
            app.CommerceStore._connect = original

    def test_configured_database_failure_rolls_back_cart_and_returns_503(self):
        _, cart = self.request("POST", "/v1/carts", {})
        original = app.STORE._persist
        app.STORE.db_url = "postgresql://unavailable"
        app.STORE._persist = lambda: (_ for _ in ()).throw(RuntimeError("db down"))
        try:
            status, error = self.request("POST", f"/v1/carts/{cart['id']}/items", {"sku": "demo-coffee", "quantity": 1})
            self.assertEqual(status, 503)
            self.assertEqual(error, {"error": "storage_unavailable", "message": "commerce storage is unavailable"})
            _, unchanged = self.request("GET", f"/v1/carts/{cart['id']}")
            self.assertEqual(unchanged["items"], [])
        finally:
            app.STORE._persist = original
            app.STORE.db_url = ""

    def test_read_contract_requires_auth_and_exports_csv(self):
        status, error = self.request("GET", "/v1/orders")
        self.assertEqual(status, 401)
        status, headers, body = self.request_with_headers("GET", "/v1/orders/export", headers={"Authorization": "Bearer commerce-local-read-token"})
        self.assertEqual(status, 200)
        self.assertEqual(headers.get("Content-Type"), "text/csv")
        self.assertEqual(headers.get("X-Has-More"), "false")
        self.assertIn("id,cart_id,status,total_minor,currency", body if isinstance(body, str) else "")

    def test_pagination_rejects_invalid_and_negative_offsets(self):
        for offset in ("abc", "-1"):
            status, _, error = self.request_with_headers("GET", f"/v1/orders?offset={offset}", headers={"Authorization": "Bearer commerce-local-read-token"})
            self.assertEqual(status, 400)
            self.assertEqual(error["error"], "invalid_offset")

    def test_pagination_rejects_out_of_range_limit(self):
        status, _, error = self.request_with_headers("GET", "/v1/orders?limit=101", headers={"Authorization": "Bearer commerce-local-read-token"})
        self.assertEqual(status, 400)
        self.assertEqual(error["error"], "invalid_limit")

    def test_readiness_and_metrics_are_observable(self):
        status, ready = self.request("GET", "/health/ready")
        self.assertEqual(status, 200)
        self.assertIn("durable", ready)
        status, metrics = self.request("GET", "/metrics")
        self.assertEqual(status, 200)
        self.assertEqual(metrics["service"], "commerce-sandbox")

    def test_invalid_item_does_not_change_cart(self):
        _, cart = self.request("POST", "/v1/carts", {})
        status, error = self.request("POST", f"/v1/carts/{cart['id']}/items", {"sku": "missing", "quantity": 1})
        self.assertEqual(status, 422)
        self.assertEqual(error["error"], "invalid_item")
        _, unchanged = self.request("GET", f"/v1/carts/{cart['id']}")
        self.assertEqual(unchanged["items"], [])


if __name__ == "__main__":
    unittest.main()
