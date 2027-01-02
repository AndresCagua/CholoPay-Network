#!/usr/bin/env python3
"""Black-box HTTP probes for the isolated P20 recovery acceptance."""
from __future__ import annotations

import json
import os
import sys
import urllib.error
import urllib.request

BASE = os.environ["P20_BASE_URL"].rstrip("/")
TOKEN = os.environ["P20_READ_TOKEN"]


def request(method: str, path: str, body: dict | None = None, token: str | None = None, extra_headers: dict | None = None):
    data = None if body is None else json.dumps(body).encode()
    headers = {"Content-Type": "application/json", **(extra_headers or {})}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as exc:
        return exc.code, exc.read()


def json_result(method: str, path: str, body: dict | None = None, extra_headers: dict | None = None):
    status, raw = request(method, path, body, extra_headers=extra_headers)
    try:
        parsed = json.loads(raw)
    except (ValueError, json.JSONDecodeError):
        parsed = None
    return status, parsed


def fail(message: str) -> None:
    print(f"P20 probe failed: {message}", file=sys.stderr)
    raise SystemExit(1)


def main() -> None:
    status, ready = json_result("GET", "/health/ready")
    if status != 200 or not ready or ready.get("durable") is not True:
        fail(f"ready expected durable 200, got {status}: {ready}")

    # Seed uniquely identifiable durable state through the public API.
    status, cart = json_result("POST", "/v1/carts", {})
    if status != 201 or not isinstance(cart, dict) or not cart.get("id"):
        fail(f"cart creation failed: {status} {cart}")
    cart_id = cart["id"]
    status, _ = json_result("POST", f"/v1/carts/{cart_id}/items", {"sku": "demo-coffee", "quantity": 1})
    if status != 200:
        fail(f"item creation failed: {status}")
    status, order = json_result("POST", "/v1/orders", {"cart_id": cart_id}, {"Idempotency-Key": "p20-recovery-order"})
    if status != 201 or not isinstance(order, dict):
        fail(f"order creation failed: {status} {order}")
    order_id = order["id"]
    print(f"STATE_IDS {cart_id} {order_id}")

    # Public reads must return persisted fixture contents.
    status, got = json_result("GET", f"/v1/carts/{cart_id}")
    if status != 200 or got != {"id": cart_id, "items": [{"sku": "demo-coffee", "quantity": 1}]}:
        fail(f"cart state mismatch: {status} {got}")
    status, got = json_result("GET", f"/v1/orders/{order_id}")
    if status != 200 or not got or got.get("id") != order_id:
        fail(f"order state mismatch: {status} {got}")

    # Retain canonical representations for fixture before/after comparisons.
    print("CART_JSON " + json.dumps(json.loads(json.dumps(cart)), sort_keys=True))
    print("ORDER_JSON " + json.dumps(order, sort_keys=True))


if __name__ == "__main__":
    main()
