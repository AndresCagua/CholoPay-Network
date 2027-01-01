#!/bin/sh
set -eu
umask 077
CA_DIR=${PAYMENT_CA_DIR:-/ca}
TRUST_DIR=${PAYMENT_TRUST_DIR:-/trust}
IDENTITIES_DIR=${PAYMENT_IDENTITIES_DIR:-/identities}
mkdir -p "$TRUST_DIR" "$CA_DIR"
if [ -e "$TRUST_DIR/ca.crt" ]; then
  echo 'synthetic PKI already initialized; refusing to reuse credential volumes' >&2
  exit 1
fi
openssl req -x509 -newkey rsa:3072 -nodes -days 365 \
  -subj '/CN=CholoPay Synthetic S3 Root' \
  -keyout "$CA_DIR/ca.key" -out "$TRUST_DIR/ca.crt"
: > "$CA_DIR/index.txt"
printf 'unique_subject = no\n' > "$CA_DIR/index.txt.attr"
printf '1000\n' > "$CA_DIR/serial"
printf '1000\n' > "$CA_DIR/crlnumber"
cat > "$CA_DIR/openssl.cnf" <<EOF
[ ca ]
default_ca = issuer
[ issuer ]
dir = $CA_DIR
database = \$dir/index.txt
new_certs_dir = \$dir/newcerts
certificate = $TRUST_DIR/ca.crt
private_key = \$dir/ca.key
serial = \$dir/serial
crlnumber = \$dir/crlnumber
default_md = sha256
default_days = 30
default_crl_days = 30
policy = policy_any
[ policy_any ]
commonName = supplied
[ req ]
distinguished_name = req_dn
[ req_dn ]
commonName = Common Name
EOF
mkdir -p "$CA_DIR/newcerts"
for id in cholonet bank-costa bank-sierra bank-oriente; do
  d="$IDENTITIES_DIR/${id}"
  mkdir -p "$d"
  openssl req -new -newkey rsa:2048 -nodes -subj "/CN=${id}" \
    -keyout "$d/${id}.key" -out "$d/${id}.csr"
  printf 'extendedKeyUsage=serverAuth,clientAuth\nsubjectAltName=DNS:%s\n' "$id" > "$d/${id}.ext"
  openssl ca -batch -config "$CA_DIR/openssl.cnf" -in "$d/${id}.csr" \
    -days 30 -extfile "$d/${id}.ext" -out "$d/${id}.crt" >/dev/null 2>&1
  chmod 0444 "$d/${id}.crt"
  chmod 0400 "$d/${id}.key"
done
openssl ca -gencrl -config "$CA_DIR/openssl.cnf" -out "$TRUST_DIR/retired.crl.pem" >/dev/null 2>&1
chmod 0444 "$TRUST_DIR/retired.crl.pem"
chmod 0444 "$TRUST_DIR/ca.crt"
chmod 0400 "$CA_DIR/ca.key"
