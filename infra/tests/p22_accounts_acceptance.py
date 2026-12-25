import json
import os
import urllib.error
import urllib.parse
import urllib.request
import uuid

BANKS = {
    "costa": {
        "api": "http://bank-core:8080",
        "ui": "http://bank-costa-web:3000",
        "admin_token": os.environ["COSTA_BANK_API_TOKEN"],
    },
    "sierra": {
        "api": "http://bank-core-sierra:8080",
        "ui": "http://bank-sierra-web",
        "admin_token": os.environ["SIERRA_BANK_API_TOKEN"],
    },
    "oriente": {
        "api": "http://bank-core-oriente:8080",
        "ui": "http://bank-oriente-web",
        "admin_token": os.environ["ORIENTE_BANK_API_TOKEN"],
    },
}


def request(url, method="GET", token=None, body=None, extra_headers=None):
    data = None if body is None else json.dumps(body).encode()
    headers = {"Accept": "application/json"}
    if data is not None:
        headers["Content-Type"] = "application/json"
    if token is not None:
        headers["Authorization"] = f"Bearer {token}"
    if extra_headers:
        headers.update(extra_headers)
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            payload = response.read()
            return response.status, json.loads(payload) if payload else None
    except urllib.error.HTTPError as error:
        payload = error.read()
        return error.code, json.loads(payload) if payload else None


def require(condition, message):
    if not condition:
        raise AssertionError(message)


def main():
    customer_tokens = {}
    account_ids = {}
    for bank_name, bank in BANKS.items():
        for forbidden in ("/api/internal/v1/inter-network/transfers", "/api/v1/transfers/internal"):
            try:
                with urllib.request.urlopen(f"{bank['ui']}{forbidden}", timeout=5) as response:
                    status = response.status
            except urllib.error.HTTPError as error:
                status = error.code
            require(status in (403, 404), f"{bank_name}: proxy exposed {forbidden} with HTTP {status}")
        reference = f"p22-ui-{bank_name}-{uuid.uuid4()}"
        status, customer = request(
            f"{bank['api']}/v1/customers",
            method="POST",
            token=bank["admin_token"],
            body={"synthetic_reference": reference},
        )
        require(status == 201, f"{bank_name}: customer onboarding returned {status}")
        token = customer.get("access_token")
        accounts = customer.get("accounts")
        require(isinstance(token, str) and token, f"{bank_name}: onboarding omitted customer token")
        require(isinstance(accounts, list) and accounts, f"{bank_name}: onboarding omitted customer accounts")
        customer_tokens[bank_name] = token
        account_ids[bank_name] = accounts[0]["account_id"]

        status, response = request(f"{bank['ui']}/api/v1/accounts", token=token)
        require(status == 200, f"{bank_name}: UI proxy account list returned {status}")
        require([item["account_id"] for item in response["accounts"]] == [account_ids[bank_name]], f"{bank_name}: UI proxy returned an unexpected account set")

        account_id = account_ids[bank_name]
        status, balance = request(f"{bank['ui']}/api/v1/accounts/{account_id}/balance", token=token)
        require(status == 200 and balance["account_id"] == account_id, f"{bank_name}: UI proxy balance read failed")
        status, movements = request(f"{bank['ui']}/api/v1/accounts/{account_id}/movements?limit=25", token=token)
        require(status == 200 and isinstance(movements.get("data"), list), f"{bank_name}: UI proxy movements read failed")
        require(movements.get("next_cursor") is None, f"{bank_name}: a fresh synthetic account unexpectedly has another movement page")
        status, transfer_history = request(f"{bank['ui']}/api/v1/accounts/{account_id}/transfers?limit=25", token=token)
        require(status == 200 and transfer_history.get("data") == [] and transfer_history.get("next_cursor") is None,
                f"{bank_name}: customer-scoped transfer history returned an unexpected initial page")

        status, _ = request(f"{bank['ui']}/api/v1/accounts", token=bank["admin_token"])
        require(status == 401, f"{bank_name}: bank-admin token was accepted for customer account reads")
        status, _ = request(f"{bank['ui']}/api/v1/accounts")
        require(status == 401, f"{bank_name}: missing customer token was accepted")
        status, _ = request(f"{bank['ui']}/api/v1/accounts/{account_id}/transfers", token=bank["admin_token"])
        require(status == 401, f"{bank_name}: bank-admin token was accepted for transfer history")
        status, _ = request(f"{bank['ui']}/api/v1/accounts/{account_id}/transfers")
        require(status == 401, f"{bank_name}: missing customer token was accepted for transfer history")
        transfer_body = {"source_account_id": account_id, "destination_account_id": str(uuid.uuid4()), "amount_minor": 1, "currency": "USD"}
        transfer_headers = {"Idempotency-Key": f"p22-probe-{uuid.uuid4()}"}
        status, _ = request(f"{bank['ui']}/api/v1/transfers", method="POST", token=bank["admin_token"], body=transfer_body, extra_headers=transfer_headers)
        require(status == 401, f"{bank_name}: bank-admin token was accepted for a public transfer")
        status, _ = request(f"{bank['ui']}/api/v1/transfers", method="POST", body=transfer_body, extra_headers=transfer_headers)
        require(status == 401, f"{bank_name}: missing customer token was accepted for a public transfer")
        status, rejection = request(f"{bank['ui']}/api/v1/transfers", method="POST", token=token, body=transfer_body, extra_headers=transfer_headers)
        require(status == 404 and rejection.get("code") == "account_not_found", f"{bank_name}: same-origin transfer proxy did not enforce customer-owned destinations")

    require(len(set(customer_tokens.values())) == len(BANKS), "Separate bank onboarding returned duplicate customer tokens")
    for bank_name in ("sierra", "oriente"):
        status, response = request(f"{BANKS[bank_name]['api']}/v1/accounts", token=customer_tokens["costa"])
        require(status in (200, 401), f"{bank_name}: direct bank-core returned unexpected HTTP {status} for Costa's token")
        if status == 200:
            require(response.get("accounts") == [], f"{bank_name}: direct bank-core exposed accounts for Costa's token")
        status, response = request(f"{BANKS[bank_name]['ui']}/api/v1/accounts", token=customer_tokens["costa"])
        require(status in (200, 401), f"{bank_name}: UI proxy returned unexpected HTTP {status} for Costa's token")
        if status == 200:
            require(response.get("accounts") == [], f"{bank_name}: UI proxy exposed accounts for Costa's token")
        status, _ = request(f"{BANKS[bank_name]['ui']}/api/v1/accounts/{account_ids[bank_name]}/transfers", token=customer_tokens["costa"])
        require(status == 404, f"{bank_name}: Costa's token read another customer's transfer history")

    print("P22 ACCOUNTS + TRANSFERS ACCEPTANCE PASS: three-bank customer scope, same-origin proxies, balances, movements, transfer history, transfer auth, and cross-bank data isolation")


if __name__ == "__main__":
    main()
