"""HTTP-only acceptance probe for synthetic P20 Commerce read behavior."""
from __future__ import annotations

import argparse
import csv
import io
import json
import os
import sys
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen


class ProbeFailure(Exception):
    pass


def request(base_url: str, path: str, method: str = "GET", token: str | None = None,
            body: dict | None = None, idempotency_key: str | None = None):
    headers = {}
    data = None
    if token is not None:
        headers["Authorization"] = f"Bearer {token}"
    if body is not None:
        data = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    if idempotency_key:
        headers["Idempotency-Key"] = idempotency_key
    req = Request(base_url.rstrip("/") + path, data=data, headers=headers, method=method)
    try:
        with urlopen(req, timeout=10) as response:
            status, response_headers, raw = response.status, response.headers, response.read()
    except HTTPError as error:
        status, response_headers, raw = error.code, error.headers, error.read()
    except (URLError, TimeoutError, OSError) as error:
        raise ProbeFailure(f"HTTP request failed for {path}: {type(error).__name__}") from None
    content_type = response_headers.get_content_type()
    if content_type == "text/csv":
        parsed = raw.decode("utf-8")
    else:
        try:
            parsed = json.loads(raw)
        except (ValueError, UnicodeDecodeError):
            parsed = None
    return status, response_headers, parsed


def require(condition: bool, message: str):
    if not condition:
        raise ProbeFailure(message)


def json_request(base, path, token=None, method="GET", body=None, key=None):
    status, headers, payload = request(base, path, method, token, body, key)
    return status, headers, payload


def run(base_url: str, token: str):
    require(bool(token), "a synthetic read token is required")
    # Establish distinct synthetic records through the public HTTP surface.
    key = "p20-read-probe-checkout"
    status, _, cart = json_request(base_url, "/v1/carts", method="POST", body={})
    require(status == 201 and isinstance(cart, dict) and cart.get("id"), "cart creation failed")
    status, _, _ = json_request(base_url, f"/v1/carts/{cart['id']}/items", method="POST",
                                body={"sku": "demo-mug", "quantity": 1})
    require(status == 200, "synthetic cart item creation failed")
    status, _, first = json_request(base_url, "/v1/checkout", method="POST",
                                    body={"cart_id": cart["id"]}, key=key)
    require(status == 201 and isinstance(first, dict) and first.get("order", {}).get("id"),
            "checkout creation failed")
    status, _, replay = json_request(base_url, "/v1/checkout", method="POST",
                                     body={"cart_id": cart["id"]}, key=key)
    require(status == 200 and replay == first, "checkout replay did not return the original result")
    order_id = first["order"]["id"]

    other_cart_status, _, other_cart = json_request(base_url, "/v1/carts", method="POST", body={})
    require(other_cart_status == 201 and isinstance(other_cart, dict) and other_cart.get("id"),
            "second cart creation failed")
    status, _, _ = json_request(base_url, f"/v1/carts/{other_cart['id']}/items", method="POST",
                                body={"sku": "demo-coffee", "quantity": 1})
    require(status == 200, "second synthetic cart item creation failed")
    status, _, second = json_request(base_url, "/v1/orders", method="POST",
                                     body={"cart_id": other_cart["id"]}, key="p20-read-probe-order")
    require(status == 201 and isinstance(second, dict) and second.get("id"), "second order creation failed")
    expected_ids = {order_id, second["id"]}

    status, _, initial = json_request(base_url, "/v1/orders?limit=100&offset=0", token)
    require(status == 200 and isinstance(initial, dict), "configured-token read failed")
    initial_items = initial.get("items")
    require(isinstance(initial_items, list) and len(initial_items) == len(expected_ids)
            and {order.get("id") for order in initial_items} == expected_ids,
            "authorized read does not match the isolated probe orders")

    # Take the baseline before either denial so a 401 cannot hide a state change.
    status, _, denied = json_request(base_url, "/v1/orders")
    require(status == 401 and isinstance(denied, dict) and denied.get("error") == "unauthorized",
            "read without a credential was not denied")
    status, _, denied = json_request(base_url, "/v1/orders", token="p20-invalid-synthetic-token")
    require(status == 401 and isinstance(denied, dict) and denied.get("error") == "unauthorized",
            "invalid synthetic credential was not denied")

    for limit in ("0", "101", "-1"):
        status, _, payload = json_request(base_url, "/v1/orders?" + urlencode({"limit": limit}), token)
        require(status == 400 and isinstance(payload, dict) and payload.get("error") == "invalid_limit",
                f"invalid limit {limit} was not rejected contractually")
    for offset in ("-1", "abc"):
        status, _, payload = json_request(base_url, "/v1/orders?" + urlencode({"offset": offset}), token)
        require(status == 400 and isinstance(payload, dict) and payload.get("error") == "invalid_offset",
                f"invalid offset {offset} was not rejected contractually")
    status, _, first_page = json_request(base_url, "/v1/orders?limit=1&offset=0", token)
    require(status == 200 and len(first_page.get("items", [])) == 1 and first_page.get("has_more") is True
            and first_page.get("next_offset") == 1, "first pagination boundary is incorrect")
    status, _, last_page = json_request(base_url, "/v1/orders?limit=1&offset=1", token)
    require(status == 200 and len(last_page.get("items", [])) == 1 and last_page.get("has_more") is False
            and last_page.get("next_offset") is None, "last pagination boundary is incorrect")
    ids = [first_page["items"][0]["id"], last_page["items"][0]["id"]]
    require(len(set(ids)) == 2 and set(ids) == expected_ids, "valid pages omit or duplicate probe orders")
    status, _, end_page = json_request(base_url, "/v1/orders?limit=100&offset=2", token)
    require(status == 200 and end_page.get("items") == [] and end_page.get("has_more") is False,
            "empty end boundary is incorrect")

    for denied_token in (None, f"{token}-invalid"):
        status, _, denied = request(base_url, "/v1/orders/export", token=denied_token)
        require(status == 401 and isinstance(denied, dict) and denied.get("error") == "unauthorized",
                "CSV export must reject missing or invalid credentials")

    status, headers, csv_body = request(base_url, "/v1/orders/export", token=token)
    require(status == 200 and headers.get_content_type() == "text/csv" and headers.get("X-Has-More") == "false",
            "CSV status or response headers are incorrect")
    rows = list(csv.DictReader(io.StringIO(csv_body))) if isinstance(csv_body, str) else []
    require({row.get("id") for row in rows} == expected_ids, "CSV IDs differ from the isolated probe orders")
    require(len(rows) == len(initial_items), "CSV row count differs from authorized order count")
    require(csv_body.splitlines()[0] == "id,cart_id,status,total_minor,currency", "CSV header differs from contract")
    status, _, final = json_request(base_url, "/v1/orders?limit=100&offset=0", token)
    require(status == 200 and final.get("items") == initial_items, "read requests changed order state")

    print("P20 READ AUTHORIZATION PASS")
    print("P20 READ PAGINATION PASS")
    print("P20 READ REPLAY AND CSV PASS")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default=os.environ.get("COMMERCE_BASE_URL", "http://commerce:8081"))
    parser.add_argument("--token-env", default="COMMERCE_READ_TOKEN", help="environment variable containing the configured synthetic read token")
    args = parser.parse_args(argv)
    try:
        run(args.base_url, os.environ.get(args.token_env, ""))
    except ProbeFailure as error:
        print(f"P20 READ ACCEPTANCE FAIL: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
