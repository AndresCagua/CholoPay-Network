#!/bin/sh
set -eu
umask 077
mkdir -p /trust /ca
if [ -e /trust/ca.crt ]; then
  echo 'synthetic PKI already initialized; refusing to reuse credential volumes' >&2
  exit 1
fi
openssl req -x509 -newkey rsa:3072 -nodes -days 30 \
  -subj '/CN=CholoPay Synthetic S3 Root' \
  -keyout /ca/ca.key -out /trust/ca.crt
for id in cholonet bank-costa bank-sierra bank-oriente; do
  d="/identities/${id}"
  mkdir -p "$d"
  openssl req -new -newkey rsa:2048 -nodes -subj "/CN=${id}" \
    -keyout "$d/${id}.key" -out "$d/${id}.csr"
  printf 'extendedKeyUsage=serverAuth,clientAuth\nsubjectAltName=DNS:%s\n' "$id" > "$d/${id}.ext"
  openssl x509 -req -in "$d/${id}.csr" -CA /trust/ca.crt -CAkey /ca/ca.key \
    -CAcreateserial -days 30 -extfile "$d/${id}.ext" -out "$d/${id}.crt"
  chmod 0444 "$d/${id}.crt"
  chmod 0400 "$d/${id}.key"
done
chmod 0444 /trust/ca.crt
chmod 0400 /ca/ca.key
