#!/usr/bin/env python3
"""Obtiene un QR estático emitido por el banco para una CholoKey registrada."""

import json
import os
import sys
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen


bank_url = os.environ.get("BANK_URL", "http://localhost:8081").rstrip("/")
customer_token = os.environ.get("CUSTOMER_TOKEN")
key_id = os.environ.get("KEY_ID")
if not customer_token or not key_id:
    sys.exit("Define CUSTOMER_TOKEN y KEY_ID para solicitar un QR registrado.")

request = Request(
    f"{bank_url}/v1/keys/{key_id}/qr",
    headers={"Authorization": f"Bearer {customer_token}"},
)
try:
    with urlopen(request, timeout=10) as response:
        result = json.load(response)
except HTTPError as error:
    detail = error.read().decode("utf-8", errors="replace")
    sys.exit(f"No se pudo obtener el QR (HTTP {error.code}): {detail}")
except URLError as error:
    sys.exit(f"No se pudo conectar con el banco: {error.reason}")

payload = result.get("payload")
if not isinstance(payload, str) or not payload:
    sys.exit("El banco no devolvió un payload QR.")
print("Payload QR CholoKey:")
print(payload)
