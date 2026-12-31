import json
import os
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen


BASE_URL = os.environ.get("QR_INTERBANK_NETWORK_BASE_URL", "http://network:8080").rstrip("/")
OPERATOR_TOKEN = os.environ.get("OPERATOR_CONSOLE_TOKEN", "").strip()
AMOUNT_MINOR = 100000

PARTICIPANTS = (
    ("SIERRA", "00000000-0000-4000-8000-000000000102"),
    ("ORIENTE", "00000000-0000-4000-8000-000000000103"),
)


def fund(participant_name, participant_id):
    body = json.dumps({
        "amount_minor": AMOUNT_MINOR,
        "currency": "USD",
        "reason": "local synthetic QR interbank settlement float",
    }).encode("utf-8")
    request = Request(
        f"{BASE_URL}/internal/v1/operator/settlement-accounts/{participant_id}/funding",
        data=body,
        headers={
            "Authorization": f"Bearer {OPERATOR_TOKEN}",
            "Content-Type": "application/json",
            "Idempotency-Key": f"qr-interbank-sandbox-opening-v1-{participant_name.lower()}",
        },
        method="POST",
    )

    for attempt in range(8):
        try:
            with urlopen(request, timeout=5) as response:
                result = json.loads(response.read())
                if response.status not in (200, 201):
                    raise RuntimeError(f"{participant_name} funding returned HTTP {response.status}")
                if result.get("participant_id") != participant_id or result.get("currency") != "USD":
                    raise RuntimeError(f"{participant_name} funding returned an unexpected account")
                print(f"{participant_name}: balance_minor={result['balance_minor']} USD, journal={result['funding_journal_id']}")
                return
        except HTTPError as error:
            detail = error.read().decode("utf-8", errors="replace")
            if error.code >= 500 and attempt < 7:
                time.sleep(1)
                continue
            raise RuntimeError(f"{participant_name} funding rejected (HTTP {error.code}): {detail}") from error
        except URLError as error:
            if attempt == 7:
                raise RuntimeError(f"{participant_name} funding service is unreachable: {error.reason}") from error
            time.sleep(1)


if not OPERATOR_TOKEN:
    raise SystemExit("OPERATOR_CONSOLE_TOKEN is required")

for name, participant_id in PARTICIPANTS:
    fund(name, participant_id)