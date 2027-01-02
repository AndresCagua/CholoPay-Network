from pathlib import Path
import yaml

ROOT = Path("/contract") if Path("/contract/api").exists() else Path(__file__).resolve().parents[2]


def ref(operation, schema):
    content = operation.get("responses", {})
    for response in content.values():
        for media in response.get("content", {}).values():
            if media.get("schema", {}).get("$ref") == f"#/components/schemas/{schema}":
                return True
    return False


def assert_security(operation, expected):
    assert operation.get("security") == expected, operation


def assert_problem(operation, statuses):
    for status in statuses:
        response = operation["responses"][str(status)]
        assert "application/problem+json" in response.get("content", {}), (status, response)
        assert ref({"responses": {str(status): response}}, "ProblemDetails"), (status, response)


def main():
    bank = yaml.safe_load((ROOT / "api/bank.openapi.yaml").read_text())
    network = yaml.safe_load((ROOT / "api/network.openapi.yaml").read_text())
    assert bank["openapi"] == "3.1.2"
    assert network["openapi"] == "3.1.2"

    wallet_session = bank["paths"]["/v1/wallet/session"]["get"]
    assert_security(wallet_session, [{"oidcCustomerBearer": []}])
    assert {"200", "401", "503"} <= set(wallet_session["responses"])
    session_success = wallet_session["responses"]["200"]
    assert session_success["headers"]["Cache-Control"]["schema"]["const"] == "no-store"
    assert session_success["content"]["application/json"]["schema"]["required"] == ["session_id"]

    for suffix in ("balance", "movements", "journals", "journals/export", "transfers"):
        operation = bank["paths"][f"/v1/wallet/accounts/{{accountId}}/{suffix}"]["get"]
        assert_security(operation, [{"oidcCustomerBearer": []}])
        assert {"200", "401", "404", "503"} <= set(operation["responses"])

    wallet_transfer = bank["paths"]["/v1/wallet/transfers"]["post"]
    assert_security(wallet_transfer, [{"oidcCustomerBearer": []}])
    assert wallet_transfer["parameters"][0]["name"] == "Idempotency-Key"
    assert wallet_transfer["requestBody"]["content"]["application/json"]["schema"]["$ref"].endswith("PublicTransferInput")
    assert ref(wallet_transfer, "PublicTransferResult")
    assert_problem(wallet_transfer, [400, 401, 404, 409, 422, 503])

    transfer = bank["paths"]["/v1/transfers"]["post"]
    assert_security(transfer, [{"customerBearer": []}])
    assert transfer["parameters"][0]["name"] == "Idempotency-Key"
    assert transfer["requestBody"]["content"]["application/json"]["schema"]["$ref"].endswith("PublicTransferInput")
    assert ref(transfer, "PublicTransferResult")
    assert_problem(transfer, [400, 401, 404, 409, 422])
    invalid_description = transfer["responses"]["400"]["description"].lower()
    assert "importe" in invalid_description and "json" in invalid_description and "uuid" in invalid_description

    history = bank["paths"]["/v1/accounts/{accountId}/transfers"]["get"]
    assert_security(history, [{"customerBearer": []}])
    assert ref(history, "TransferHistoryPage")
    assert_problem(history, [400, 401, 404])
    limit = next(parameter for parameter in history["parameters"] if parameter["name"] == "limit")
    assert limit["schema"]["minimum"] == 1 and limit["schema"]["maximum"] == 100
    history_item = bank["components"]["schemas"]["TransferHistoryItem"]["properties"]
    assert history_item["state"]["const"] == "COMPLETED"
    assert "idempotency_key" not in history_item and "correlation_id" not in history_item

    # T3 contract remains present.
    for path, method in [
        ("/v1/participants/{participantId}", "get"),
        ("/v1/payment-intents/{paymentIntentId}", "get"),
        ("/v1/payment-intents/{paymentIntentId}/refunds", "post"),
        ("/v1/accounts/{accountId}/movements", "get"),
        ("/v1/accounts/{accountId}/journals", "get"),
    ]:
        assert method in bank["paths"][path]

    public = {
        "/v1/keys": ("post", "CholoKeyCreate", "CholoKey"),
        "/v1/keys/{keyId}": ("get", None, "CholoKey"),
        "/v1/keys/{keyId}/suspend": ("post", None, None),
        "/v1/keys/{keyId}/block": ("post", None, None),
        "/v1/keys/{keyId}/delete": ("post", None, None),
        "/v1/keys/{keyId}/qr": ("get", None, "QrResponse"),
        "/v1/keys/{keyId}/qr/dynamic": ("post", "DynamicQrCreate", "QrResponse"),
        "/v1/qr/verify": ("post", "QrVerify", "QrVerification"),
        "/v1/qr/payments": ("post", "QrPaymentInput", "QrPaymentResult"),
        "/v1/qr/reservations": ("post", "QrReservationInput", "QrReservationResult"),
        "/v1/qr/reservations/{transfer_id}": ("get", None, "QrReservationResult"),
    }
    for path, (method, request_schema, response_schema) in public.items():
        assert path in bank["paths"]
        operation = bank["paths"][path][method]
        if path == "/v1/qr/verify":
            expected_security = []
        elif path in {"/v1/qr/payments", "/v1/qr/reservations", "/v1/qr/reservations/{transfer_id}"}:
            expected_security = [{"customerBearer": []}]
        else:
            expected_security = [{"bearerAuth": []}]
        assert_security(operation, expected_security)
        if request_schema:
            body = operation["requestBody"]
            assert body["required"] is True
            assert body["content"]["application/json"]["schema"]["$ref"].endswith(request_schema)
        if response_schema:
            assert ref(operation, response_schema)
        assert "responses" in operation

    assert "get" not in bank["paths"]["/v1/keys"]  # no public enumeration
    assert_problem(bank["paths"]["/v1/keys"]["post"], [400, 401, 409, 503])
    assert_problem(bank["paths"]["/v1/keys/{keyId}"]["get"], [404, 503])
    for path in ["/v1/keys/{keyId}/suspend", "/v1/keys/{keyId}/block", "/v1/keys/{keyId}/delete"]:
        assert_problem(bank["paths"][path]["post"], [400, 404, 409])
    assert_problem(bank["paths"]["/v1/keys/{keyId}/qr"]["get"], [404, 409])
    assert_problem(bank["paths"]["/v1/keys/{keyId}/qr/dynamic"]["post"], [400, 404])
    assert_problem(bank["paths"]["/v1/qr/verify"]["post"], [409])
    qr_owner_claim = bank["components"]["schemas"]["QrOwnerClaimInput"]
    assert "transfer_id" in qr_owner_claim["required"]
    owner_claim = bank["paths"]["/v1/qr/owner-claims"]["post"]
    assert_security(owner_claim, [{"qrOwnerBearer": []}])
    assert ref(owner_claim, "QrOwnerClaimResult")
    assert "503" in owner_claim["responses"]
    owner_claim_result = bank["components"]["schemas"]["QrOwnerClaimResult"]
    assert set(owner_claim_result["properties"]["status"]["enum"]) == {"CLAIMED", "REJECTED_TERMINAL_EVIDENCE"}
    assert owner_claim_result["properties"]["decisionId"]["format"] == "uuid"
    qr_payment = bank["paths"]["/v1/qr/payments"]["post"]
    assert_problem(qr_payment, [400, 401, 409, 422, 503])
    assert qr_payment["parameters"][0]["name"] == "Idempotency-Key"
    qr_result = bank["components"]["schemas"]["QrPaymentResult"]
    assert set(qr_result["properties"]["state"]["enum"]) == {
        "COMPLETED", "PENDING", "REJECTED", "UNKNOWN_PENDING_RECONCILIATION"
    }
    assert set(qr_result["properties"]["event_id"]["type"]) == {"string", "null"}
    sandbox_funding = bank["paths"]["/internal/v1/sandbox/funding"]["post"]
    assert_security(sandbox_funding, [{"sandboxOperatorBearer": []}])
    assert sandbox_funding["parameters"][0]["name"] == "Idempotency-Key"
    assert sandbox_funding["requestBody"]["content"]["application/json"]["schema"]["$ref"].endswith("SandboxFundingInput")
    assert ref(sandbox_funding, "SandboxFundingResult")
    assert_problem(sandbox_funding, [400, 401, 404, 409, 422, 503])
    assert "deshabilitada por defecto" in sandbox_funding["description"]
    assert bank["components"]["schemas"]["SandboxFundingInput"]["properties"]["amount_minor"]["maximum"] == 100000
    qr_reservation = bank["paths"]["/v1/qr/reservations"]["post"]
    assert qr_reservation["parameters"][0]["name"] == "Idempotency-Key"
    assert_problem(qr_reservation, [400, 401, 404, 409, 422, 503])
    assert_problem(bank["paths"]["/v1/qr/reservations/{transfer_id}"]["get"], [401, 404, 503])
    assert "no verifica ni consume el QR" in qr_reservation["description"]
    assert "Deshabilitado por defecto" in qr_reservation["description"]
    assert bank["components"]["schemas"]["QrReservationInput"]["properties"]["payment_fingerprint"]["pattern"] == "^[0-9a-f]{64}$"
    assert bank["components"]["schemas"]["QrPaymentResult"]["properties"]["reference"]["type"] == ["string", "null"]

    settlement = network["paths"]["/internal/v1/settlements"]["post"]
    assert_security(settlement, [{"qrParticipantBearer": []}])
    assert "401" in settlement["responses"]
    owner_terminal = network["paths"]["/internal/v1/qr-instruction-terminals/owner"]["post"]
    assert_security(owner_terminal, [{"qrParticipantBearer": []}])
    assert owner_terminal["requestBody"]["content"]["application/json"]["schema"]["$ref"].endswith("QrOwnerTerminalDecision")
    assert "202" in owner_terminal["responses"] and "200" in owner_terminal["responses"]
    owner_terminal_schema = network["components"]["schemas"]["QrOwnerTerminalDecision"]
    assert set(owner_terminal_schema["required"]) == {"transfer_id", "owner_participant_id", "decision", "decision_id", "authorization_reference"}

    internal = {
        "/internal/v1/directory/keys": "post",
        "/internal/v1/directory/keys/{keyID}": "get",
        "/internal/v1/directory/keys/{keyID}/suspend": "post",
        "/internal/v1/directory/keys/{keyID}/block": "post",
        "/internal/v1/directory/keys/{keyID}/delete": "post",
        "/internal/v1/directory/resolve": "post",
        "/internal/v1/directory/port": "post",
    }
    for path, method in internal.items():
        assert path in network["paths"] and method in network["paths"][path], (path, method)
        assert network["paths"][path][method].get("security") == [{"serviceBearer": []}]
    resolve = network["paths"]["/internal/v1/directory/resolve"]["post"]
    assert resolve["requestBody"]["content"]["application/json"]["schema"]["$ref"].endswith("DirectoryResolve")
    assert ref(resolve, "DirectoryResolution")
    create = network["paths"]["/internal/v1/directory/keys"]["post"]
    assert create["requestBody"]["content"]["application/json"]["schema"]["$ref"].endswith("DirectoryKeyCreate")
    assert ref(create, "DirectoryKey")
    for suffix in ("suspend", "block", "delete"):
        operation = network["paths"][f"/internal/v1/directory/keys/{{keyID}}/{suffix}"]["post"]
        assert operation["requestBody"]["content"]["application/json"]["schema"]["$ref"].endswith("DirectoryLifecycle")
        assert "202" in operation["responses"]
    assert "/v1/keys/{keyId}" not in network["paths"]

    for schema in ["ProblemDetails", "CholoKey", "CholoKeyCreate", "DynamicQrCreate", "QrResponse", "QrVerify", "QrVerification", "QrPaymentInput", "QrOwnerClaimResult", "QrPaymentResult", "QrReservationInput", "QrReservationResult", "SandboxFundingInput", "SandboxFundingResult"]:
        assert schema in bank["components"]["schemas"]
    for schema in ["DirectoryKey", "DirectoryKeyCreate", "DirectoryLifecycle", "DirectoryResolve", "DirectoryResolution", "QrOwnerTerminalDecision"]:
        assert schema in network["components"]["schemas"]
    print("OpenAPI T4c contract validation passed")


if __name__ == "__main__":
    main()
