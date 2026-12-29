#!/usr/bin/env bash
set -euo pipefail

BANK_URL="${BANK_URL:-http://localhost:8081}"
: "${CUSTOMER_TOKEN:?Define CUSTOMER_TOKEN con el token del cliente}"
: "${ACCOUNT_ID:?Define ACCOUNT_ID con el UUID de la cuenta}"

script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
key_value="$(python3 -c 'import uuid; print(uuid.uuid4())')"
idempotency_key="cholokey-test-$(python3 -c 'import uuid; print(uuid.uuid4())')"
request_body="$(jq -cn \
  --arg accountId "$ACCOUNT_ID" \
  --arg keyType "RANDOM" \
  --arg keyValue "$key_value" \
  --arg accountKind "PERSONAL" \
  '{accountId:$accountId,keyType:$keyType,keyValue:$keyValue,accountKind:$accountKind}')"

response="$(curl --silent --show-error --write-out $'\n%{http_code}' \
  --request POST "$BANK_URL/v1/keys" \
  --header "Authorization: Bearer $CUSTOMER_TOKEN" \
  --header "Idempotency-Key: $idempotency_key" \
  --header "Content-Type: application/json" \
  --data "$request_body")"
status="${response##*$'\n'}"
response_body="${response%$'\n'*}"
if [[ "$status" != "201" ]]; then
  printf 'No se pudo crear la CholoKey (HTTP %s):\n' "$status" >&2
  printf '%s\n' "$response_body" | jq -r '.detail // .message // .' >&2
  exit 1
fi

key_id="$(jq -er '.keyId' <<< "$response_body")"
printf 'CholoKey creada: %s\n' "$key_id"
BANK_URL="$BANK_URL" CUSTOMER_TOKEN="$CUSTOMER_TOKEN" KEY_ID="$key_id" \
  python3 "$script_dir/generate-qr-payload.py"
