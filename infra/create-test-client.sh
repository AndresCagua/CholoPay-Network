#!/bin/bash
# Script para crear un cliente de prueba en bank-core

BANK_URL="http://localhost:8081"
BANK_TOKEN="bank-local-test-only"

echo "Creando cliente de prueba en bank-core..."
echo ""

RESPONSE=$(curl -s -X POST "$BANK_URL/v1/customers" \
  -H "Authorization: Bearer $BANK_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"synthetic_reference": "cliente-prueba-001"}')

echo "Respuesta:"
echo "$RESPONSE" | jq '.'

echo ""
echo "=========================================="
echo "TOKEN DE CLIENTE PARA LA WALLET:"
echo "$RESPONSE" | jq -r '.access_token'
echo "=========================================="
echo ""
echo "Cuentas creadas:"
echo "$RESPONSE" | jq -r '.accounts[]'
