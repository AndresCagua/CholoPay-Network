import json
import os
import threading
import unittest
from http.server import ThreadingHTTPServer
from urllib.error import HTTPError
from urllib.request import Request, urlopen

import app


class DisputesContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), app.DisputeHandler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base = f"http://127.0.0.1:{cls.server.server_port}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join(timeout=2)

    def setUp(self):
        os.environ["DISPUTES_API_TOKEN"] = "disputes-test-secret"
        app.STORE = app.DisputeStore()

    def request(self, method, path, body=None, token="disputes-test-secret", idempotency_key=None):
        data = json.dumps(body).encode() if body is not None else None
        headers = {"Content-Type": "application/json", "Authorization": f"Bearer {token}"}
        if idempotency_key:
            headers["Idempotency-Key"] = idempotency_key
        request = Request(self.base + path, data=data, method=method, headers=headers)
        try:
            with urlopen(request) as response:
                raw = response.read()
                return response.status, dict(response.headers), json.loads(raw) if response.headers.get_content_type() == "application/json" else raw.decode()
        except HTTPError as error:
            return error.code, dict(error.headers), json.loads(error.read())

    def create_case(self, key="case-1"):
        return self.request("POST", "/v1/disputes", {"checkout_reference": "co_synthetic_1", "reason": "duplicate", "description": "synthetic exercise"}, idempotency_key=key)

    def test_create_is_idempotent_and_replay_does_not_duplicate_case(self):
        status, _, first = self.create_case()
        replay_status, _, replay = self.create_case()
        self.assertEqual(status, 201)
        self.assertEqual(replay_status, 200)
        self.assertEqual(replay["id"], first["id"])
        self.assertEqual(len(replay["events"]), 1)

    def test_lifecycle_requires_reason_and_preserves_immutable_evidence(self):
        _, _, case = self.create_case()
        status, _, invalid = self.request("POST", f"/v1/disputes/{case['id']}/transitions", {"target": "UNDER_REVIEW", "actor": "operator", "reason": ""}, idempotency_key="transition-1")
        self.assertEqual(status, 400)
        self.assertEqual(invalid["error"], "reason_required")
        status, _, changed = self.request("POST", f"/v1/disputes/{case['id']}/transitions", {"target": "EVIDENCE_REQUIRED", "actor": "operator-a", "reason": "need receipt", "evidence": [{"kind": "receipt", "reference": "evidence-1"}]}, idempotency_key="transition-2")
        self.assertEqual(status, 200)
        self.assertEqual(changed["status"], "EVIDENCE_REQUIRED")
        self.assertEqual(len(changed["events"]), 2)
        status, _, duplicate = self.request("POST", f"/v1/disputes/{case['id']}/transitions", {"target": "OPEN", "actor": "operator-a", "reason": "rewrite"}, idempotency_key="transition-3")
        self.assertEqual(status, 409)
        self.assertEqual(duplicate["error"], "invalid_transition")

    def test_case_can_resolve_and_terminal_case_cannot_reopen(self):
        _, _, case = self.create_case()
        status, _, review = self.request("POST", f"/v1/disputes/{case['id']}/transitions", {"target": "UNDER_REVIEW", "actor": "reviewer", "reason": "evidence received"}, idempotency_key="review")
        self.assertEqual(status, 200)
        status, _, resolved = self.request("POST", f"/v1/disputes/{case['id']}/transitions", {"target": "RESOLVED_CUSTOMER", "actor": "reviewer", "reason": "synthetic evidence accepted"}, idempotency_key="resolve")
        self.assertEqual(status, 200)
        self.assertEqual(resolved["status"], "RESOLVED_CUSTOMER")
        self.assertEqual(len(resolved["events"]), 3)
        status, _, error = self.request("POST", f"/v1/disputes/{case['id']}/transitions", {"target": "UNDER_REVIEW", "actor": "reviewer", "reason": "reopen"}, idempotency_key="reopen")
        self.assertEqual(status, 409)
        self.assertEqual(error["error"], "invalid_transition")

    def test_create_and_transition_idempotency_namespaces_do_not_collide(self):
        _, _, case = self.create_case("create-original")
        collision_key = f"transition:{case['id']}:review"
        status, _, _ = self.request("POST", "/v1/disputes", {"checkout_reference": "co_synthetic_other", "reason": "duplicate", "description": "another case"}, idempotency_key=collision_key)
        self.assertEqual(status, 201)
        status, _, transitioned = self.request("POST", f"/v1/disputes/{case['id']}/transitions", {"target": "UNDER_REVIEW", "actor": "reviewer", "reason": "review evidence"}, idempotency_key="review")
        self.assertEqual(status, 200)
        self.assertEqual(transitioned["status"], "UNDER_REVIEW")

    def test_csv_formula_fields_are_neutralized_without_changing_case(self):
        status, _, case = self.request("POST", "/v1/disputes", {"checkout_reference": "=HYPERLINK(1)", "reason": "=1+1", "description": "synthetic"}, idempotency_key="formula-case")
        self.assertEqual(status, 201)
        status, _, detail = self.request("GET", f"/v1/disputes/{case['id']}")
        self.assertEqual(detail["reason"], "=1+1")
        status, _, csv_body = self.request("GET", "/v1/disputes/export")
        self.assertEqual(status, 200)
        self.assertIn("'=HYPERLINK(1)", csv_body)
        self.assertIn("'=1+1", csv_body)

    def test_read_does_not_observe_state_while_failed_write_is_uncommitted(self):
        store = app.STORE
        original_persist = store.persist
        store.db_enabled = False
        store.loaded = True
        entered, release, reader_started, reader_done = (threading.Event() for _ in range(4))
        post_result, read_result = [], []
        def blocked_failure():
            entered.set()
            release.wait(3)
            raise RuntimeError("simulated storage failure")
        store.persist = blocked_failure
        try:
            writer = threading.Thread(target=lambda: post_result.append(self.request("POST", "/v1/disputes", {"checkout_reference": "co_pending", "reason": "duplicate", "description": "pending"}, idempotency_key="pending-write")))
            writer.start()
            self.assertTrue(entered.wait(2))
            def read_page():
                reader_started.set()
                read_result.append(self.request("GET", "/v1/disputes"))
                reader_done.set()
            reader = threading.Thread(target=read_page)
            reader.start()
            self.assertTrue(reader_started.wait(2))
            completed_before_rollback = reader_done.wait(0.1)
            release.set()
            writer.join(2)
            reader.join(2)
            self.assertFalse(completed_before_rollback)
            self.assertEqual(post_result[0][0], 503)
            self.assertEqual(read_result[0][2]["items"], [])
        finally:
            release.set()
            store.persist = original_persist
            store.db_enabled = False
            store.loaded = True
            store.needs_reload = False
            store.restore({"cases": {}, "keys": {}, "transition_keys": {}, "events": []})

    def test_ambiguous_commit_retry_reloads_durable_idempotency_result(self):
        store = app.STORE
        original_persist, original_load = store.persist, store.load
        store.db_enabled = True
        store.loaded = True
        durable = {}
        def commit_then_lose_ack():
            durable.update(store.snapshot())
            raise RuntimeError("commit acknowledgement lost")
        def reload_durable():
            store.restore(json.loads(json.dumps(durable)))
            store.loaded = True
            store.needs_reload = False
        store.persist, store.load = commit_then_lose_ack, reload_durable
        payload = {"checkout_reference": "co_synthetic_uncertain", "reason": "duplicate", "description": "uncertain commit"}
        try:
            status, _, failed = self.request("POST", "/v1/disputes", payload, idempotency_key="ambiguous-create")
            self.assertEqual(status, 503)
            self.assertEqual(failed["error"], "storage_unavailable")
            status, _, listed = self.request("GET", "/v1/disputes")
            self.assertEqual(status, 200)
            self.assertEqual(len(listed["items"]), 1)
            status, _, replay = self.request("POST", "/v1/disputes", payload, idempotency_key="ambiguous-create")
            self.assertEqual(status, 200)
            self.assertEqual(replay["id"], durable["cases"][replay["id"]]["id"])
        finally:
            store.persist, store.load = original_persist, original_load
            store.db_enabled = False
            store.loaded = True
            store.needs_reload = False
            store.restore({"cases": {}, "keys": {}, "transition_keys": {}, "events": []})

    def test_reads_fail_closed_and_pagination_checks_bounds_and_continuation(self):
        status, _, unauthorized = self.request("GET", "/v1/disputes", token="")
        self.assertEqual(status, 401)
        self.assertIn("message", unauthorized)
        _, _, first = self.create_case("a")
        _, _, second = self.request("POST", "/v1/disputes", {"checkout_reference": "co_synthetic_2", "reason": "not_received", "description": "synthetic"}, idempotency_key="b")
        status, _, invalid = self.request("GET", "/v1/disputes?limit=101")
        self.assertEqual(status, 400)
        status, _, page = self.request("GET", "/v1/disputes?limit=1&offset=0")
        self.assertEqual(status, 200)
        self.assertEqual(len(page["items"]), 1)
        self.assertTrue(page["has_more"])
        self.assertEqual(page["next_offset"], 1)
        status, headers, csv = self.request("GET", "/v1/disputes/export?limit=1&offset=1")
        self.assertEqual(status, 200)
        self.assertIn("text/csv", headers.get("Content-Type", ""))
        self.assertIn(second["id"], csv)

    def test_health_and_metrics_are_exposed(self):
        status, _, ready = self.request("GET", "/health/ready")
        self.assertEqual(status, 200)
        self.assertFalse(ready["durable"])
        status, _, metrics = self.request("GET", "/metrics")
        self.assertEqual(status, 200)
        self.assertEqual(metrics["service"], "disputes")


if __name__ == "__main__":
    unittest.main()
