#!/bin/sh
set -eu
umask 077
[ "$#" -eq 1 ] || { echo 'usage: revoke.sh generation-directory' >&2; exit 2; }
GENERATION=$1
CA_DIR=${PAYMENT_CA_DIR:-/ca}
TRUST_DIR=${PAYMENT_TRUST_DIR:-/trust}
CONFIG="$CA_DIR/openssl.cnf"
[ -f "$CONFIG" ] && [ -d "$GENERATION" ] || { echo 'issuer or generation unavailable' >&2; exit 1; }
for cert in "$GENERATION"/*.crt; do
  [ -f "$cert" ] || continue
  serial=$(openssl x509 -in "$cert" -noout -serial | cut -d= -f2 | tr 'a-f' 'A-F')
  if ! awk -F '\t' -v serial="$serial" 'toupper($4)==serial && $1=="R" { found=1 } END { exit !found }' "$CA_DIR/index.txt"; then
    openssl ca -config "$CONFIG" -revoke "$cert" >/dev/null 2>&1
  fi
done
tmp="$TRUST_DIR/retired.crl.pem.tmp.$$"
openssl ca -gencrl -config "$CONFIG" -out "$tmp" >/dev/null 2>&1
chmod 0444 "$tmp"
mv "$tmp" "$TRUST_DIR/retired.crl.pem"
