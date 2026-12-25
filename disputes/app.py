"""Synthetic dispute case lifecycle backed by a PostgreSQL state snapshot."""
from __future__ import annotations

import copy
import csv
import io
import json
import os
import threading
import uuid
from contextlib import closing
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlparse


TRANSITIONS = {
    "OPEN": {"EVIDENCE_REQUIRED", "UNDER_REVIEW"},
    "EVIDENCE_REQUIRED": {"UNDER_REVIEW"},
    "UNDER_REVIEW": {"EVIDENCE_REQUIRED", "RESOLVED_CUSTOMER", "RESOLVED_MERCHANT"},
    "RESOLVED_CUSTOMER": set(),
    "RESOLVED_MERCHANT": set(),
}


class DisputeStore:
    def __init__(self) -> None:
        self.lock = threading.RLock()
        self.db_url = os.environ.get("DISPUTES_DB_URL", "")
        self.loaded = not bool(self.db_url)
        self.cases: dict[str, dict[str, Any]] = {}
        self.keys: dict[str, tuple[str, str]] = {}
        self.events: list[dict[str, Any]] = []
        if self.db_url:
            self.load()

    def connect(self):
        if not self.db_url:
            return None
        try:
            import psycopg
            return psycopg.connect(self.db_url)
        except Exception:
            return None

    def snapshot(self) -> dict[str, Any]:
        return copy.deepcopy({"cases": self.cases, "keys": self.keys, "events": self.events})

    def restore(self, state: dict[str, Any]) -> None:
        self.cases = state["cases"]
        self.keys = state["keys"]
        self.events = state["events"]

    def load(self) -> None:
        if not self.db_url:
            self.loaded = True
            return
        conn = self.connect()
        if conn is None:
            raise RuntimeError("disputes storage unavailable during startup")
        with closing(conn) as db, db.cursor() as cur:
            cur.execute("SELECT state FROM disputes_state WHERE singleton = 1")
            row = cur.fetchone()
            if row:
                state = row[0]
                self.cases = state.get("cases", {})
                self.keys = {key: tuple(value) for key, value in state.get("keys", {}).items()}
                self.events = state.get("events", [])
            self.loaded = True

    def persist(self) -> None:
        if not self.db_url:
            return
        if not self.loaded:
            raise RuntimeError("disputes state has not been restored")
        conn = self.connect()
        if conn is None:
            raise RuntimeError("disputes storage unavailable")
        with closing(conn) as db, db.cursor() as cur:
            cur.execute("INSERT INTO disputes_state(singleton,state) VALUES (1,%s) ON CONFLICT(singleton) DO UPDATE SET state=EXCLUDED.state, updated_at=now()", (json.dumps(self.snapshot()),))
            db.commit()

    def create(self, payload: dict[str, Any], key: str) -> tuple[int, dict[str, Any]]:
        reference, reason, description = payload.get("checkout_reference"), payload.get("reason"), payload.get("description")
        if not all(isinstance(value, str) and value.strip() for value in (reference, reason, description)):
            return HTTPStatus.BAD_REQUEST, {"error": "invalid_case", "message": "checkout_reference, reason and description are required"}
        fingerprint = json.dumps({"checkout_reference": reference, "reason": reason, "description": description}, sort_keys=True)
        with self.lock:
            prior = self.keys.get(key)
            if prior:
                if prior[1] != fingerprint:
                    return HTTPStatus.CONFLICT, {"error": "idempotency_conflict", "message": "idempotency key was used with another case"}
                return HTTPStatus.OK, self.cases[prior[0]]
            before = self.snapshot()
            case = {"id": str(uuid.uuid4()), "checkout_reference": reference, "reason": reason, "description": description,
                    "status": "OPEN", "events": [], "created_at": __import__("datetime").datetime.now(__import__("datetime").timezone.utc).isoformat()}
            event = {"id": str(uuid.uuid4()), "case_id": case["id"], "type": "CASE_OPENED", "actor": "customer", "reason": "case created", "evidence": []}
            case["events"].append(event)
            self.cases[case["id"]] = case
            self.keys[key] = (case["id"], fingerprint)
            self.events.append(event)
            try:
                self.persist()
            except Exception:
                self.restore(before)
                raise
            return HTTPStatus.CREATED, case

    def transition(self, case_id: str, payload: dict[str, Any], key: str) -> tuple[int, dict[str, Any]]:
        target, actor, reason = payload.get("target"), payload.get("actor"), payload.get("reason")
        if not isinstance(reason, str) or not reason.strip():
            return HTTPStatus.BAD_REQUEST, {"error": "reason_required", "message": "transition reason is required"}
        if not isinstance(actor, str) or not actor.strip() or not isinstance(target, str):
            return HTTPStatus.BAD_REQUEST, {"error": "invalid_transition", "message": "target and actor are required"}
        with self.lock:
            case = self.cases.get(case_id)
            if case is None:
                return HTTPStatus.NOT_FOUND, {"error": "dispute_not_found", "message": "dispute was not found"}
            old = self.snapshot()
            replay_key = f"transition:{case_id}:{key}"
            fingerprint = json.dumps(payload, sort_keys=True)
            previous = self.keys.get(replay_key)
            if previous:
                if previous[1] != fingerprint:
                    return HTTPStatus.CONFLICT, {"error": "idempotency_conflict", "message": "transition key was used with another payload"}
                return HTTPStatus.OK, case
            if target not in TRANSITIONS.get(case["status"], set()):
                return HTTPStatus.CONFLICT, {"error": "invalid_transition", "message": "requested dispute transition is not allowed"}
            evidence = payload.get("evidence", [])
            if not isinstance(evidence, list) or any(not isinstance(item, dict) for item in evidence):
                return HTTPStatus.BAD_REQUEST, {"error": "invalid_evidence", "message": "evidence must be a list of objects"}
            event = {"id": str(uuid.uuid4()), "case_id": case_id, "type": "STATUS_CHANGED", "from": case["status"], "to": target,
                     "actor": actor, "reason": reason, "evidence": copy.deepcopy(evidence)}
            case["status"] = target
            case["events"].append(event)
            self.events.append(event)
            self.keys[replay_key] = (case_id, fingerprint)
            try:
                self.persist()
            except Exception:
                self.restore(old)
                raise
            return HTTPStatus.OK, case


STORE = DisputeStore()


class DisputeHandler(BaseHTTPRequestHandler):
    server_version = "CholoPay-Disputes/0.1"

    def json_response(self, status: int, payload: Any) -> None:
        data = json.dumps(payload, separators=(",", ":")).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def body(self) -> dict[str, Any]:
        size = int(self.headers.get("Content-Length", "0"))
        value = json.loads(self.rfile.read(size) or b"{}")
        if not isinstance(value, dict):
            raise ValueError("JSON object required")
        return value

    def authorized(self) -> bool:
        token = os.environ.get("DISPUTES_API_TOKEN", "")
        return bool(token) and self.headers.get("Authorization") == f"Bearer {token}"

    def storage_error(self) -> None:
        self.json_response(HTTPStatus.SERVICE_UNAVAILABLE, {"error": "storage_unavailable", "message": "disputes storage is unavailable"})

    def do_GET(self) -> None:  # noqa: N802
        path = urlparse(self.path).path.rstrip("/") or "/"
        if path == "/health/live":
            return self.json_response(HTTPStatus.OK, {"status": "ok", "service": "disputes"})
        if path == "/health/ready":
            try:
                if STORE.db_url and not STORE.loaded:
                    STORE.load()
                if STORE.db_url:
                    connection = STORE.connect()
                    if connection is None:
                        raise RuntimeError("database unavailable")
                    connection.close()
                return self.json_response(HTTPStatus.OK, {"status": "ok", "durable": bool(STORE.db_url)})
            except Exception:
                return self.storage_error()
        if path == "/metrics":
            return self.json_response(HTTPStatus.OK, {"service": "disputes", "cases": len(STORE.cases), "events": len(STORE.events)})
        if not path.startswith("/v1/disputes"):
            return self.json_response(HTTPStatus.NOT_FOUND, {"error": "not_found", "message": "route was not found"})
        if not self.authorized():
            return self.json_response(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized", "message": "disputes bearer authorization required"})
        parsed = urlparse(self.path)
        parts = path.split("/")
        if path == "/v1/disputes":
            query = parse_qs(parsed.query)
            try:
                limit = int(query.get("limit", ["50"])[0])
                offset = int(query.get("offset", ["0"])[0])
            except ValueError:
                return self.json_response(HTTPStatus.BAD_REQUEST, {"error": "invalid_pagination", "message": "limit and offset must be integers"})
            if not 1 <= limit <= 100 or offset < 0:
                return self.json_response(HTTPStatus.BAD_REQUEST, {"error": "invalid_pagination", "message": "limit must be 1..100 and offset non-negative"})
            rows = list(STORE.cases.values())
            page = rows[offset:offset + limit]
            more = offset + len(page) < len(rows)
            return self.json_response(HTTPStatus.OK, {"items": page, "has_more": more, "next_offset": offset + len(page) if more else None})
        if path == "/v1/disputes/export":
            query = parse_qs(parsed.query)
            try:
                limit = int(query.get("limit", ["50"])[0])
                offset = int(query.get("offset", ["0"])[0])
            except ValueError:
                return self.json_response(HTTPStatus.BAD_REQUEST, {"error": "invalid_pagination", "message": "limit and offset must be integers"})
            if not 1 <= limit <= 100 or offset < 0:
                return self.json_response(HTTPStatus.BAD_REQUEST, {"error": "invalid_pagination", "message": "limit must be 1..100 and offset non-negative"})
            rows = list(STORE.cases.values())[offset:offset + limit + 1]
            more = len(rows) > limit
            output = io.StringIO()
            writer = csv.writer(output)
            writer.writerow(["id", "checkout_reference", "reason", "status", "created_at"])
            for case in rows[:limit]:
                writer.writerow([case["id"], case["checkout_reference"], case["reason"], case["status"], case["created_at"]])
            data = output.getvalue().encode()
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", "text/csv; charset=utf-8")
            self.send_header("Content-Disposition", f'attachment; filename="disputes-{offset}.csv"')
            self.send_header("X-Has-More", str(more).lower())
            if more:
                self.send_header("X-Next-Offset", str(offset + limit))
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            return
        if len(parts) == 4 and parts[1:3] == ["v1", "disputes"]:
            case = STORE.cases.get(parts[3])
            return self.json_response(HTTPStatus.OK if case else HTTPStatus.NOT_FOUND, case or {"error": "dispute_not_found", "message": "dispute was not found"})
        return self.json_response(HTTPStatus.NOT_FOUND, {"error": "not_found", "message": "route was not found"})

    def do_POST(self) -> None:  # noqa: N802
        path = urlparse(self.path).path.rstrip("/")
        if not path.startswith("/v1/disputes"):
            return self.json_response(HTTPStatus.NOT_FOUND, {"error": "not_found", "message": "route was not found"})
        if not self.authorized():
            return self.json_response(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized", "message": "disputes bearer authorization required"})
        try:
            body = self.body()
        except (ValueError, json.JSONDecodeError):
            return self.json_response(HTTPStatus.BAD_REQUEST, {"error": "invalid_json", "message": "request body must be a JSON object"})
        key = self.headers.get("Idempotency-Key", "").strip()
        if not key:
            return self.json_response(HTTPStatus.BAD_REQUEST, {"error": "idempotency_key_required", "message": "Idempotency-Key is required"})
        try:
            if path == "/v1/disputes":
                status, result = STORE.create(body, key)
            else:
                parts = path.split("/")
                if len(parts) != 5 or parts[1:3] != ["v1", "disputes"] or parts[4] != "transitions":
                    return self.json_response(HTTPStatus.NOT_FOUND, {"error": "not_found", "message": "route was not found"})
                status, result = STORE.transition(parts[3], body, key)
            return self.json_response(status, result)
        except Exception:
            return self.storage_error()

    def log_message(self, format: str, *args: Any) -> None:
        if os.environ.get("ACCESS_LOG", "0") == "1":
            super().log_message(format, *args)


def main() -> None:
    server = ThreadingHTTPServer(("0.0.0.0", int(os.environ.get("PORT", "8082"))), DisputeHandler)
    server.serve_forever()


if __name__ == "__main__":
    main()
