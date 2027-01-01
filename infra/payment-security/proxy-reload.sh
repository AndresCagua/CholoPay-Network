#!/bin/sh
set -eu
umask 077
IDENTITY_DIR=${PAYMENT_IDENTITY_DIR:-/identity}
ACK_DIR=${PAYMENT_ACK_DIR:-/ack}
RUNTIME_DIR=${PAYMENT_RUNTIME_DIR:-/run/payment-security}
PROXY_ID=${PAYMENT_PROXY_ID:?PAYMENT_PROXY_ID must identify this proxy}
NGINX=${NGINX_BIN:-nginx}
OPENSSL=${OPENSSL_BIN:-openssl}
SHA256SUM=${SHA256SUM_BIN:-sha256sum}
CRL=${PAYMENT_RETIRED_CRL:-/trust/retired.crl.pem}
CURL=${CURL_BIN:-curl}
TIMEOUT_BIN=${TIMEOUT_BIN:-timeout}
POLL_SECONDS=${PAYMENT_POLL_SECONDS:-2}
TIMEOUT=${PAYMENT_PROOF_TIMEOUT:-5}
ONCE=${PAYMENT_ONCE:-0}
MAX_ATTEMPTS=${PAYMENT_MAX_ATTEMPTS:-0}
attempts=0
case "$PROXY_ID" in cholonet|bank-costa|bank-sierra|bank-oriente) ;; *) echo 'invalid PAYMENT_PROXY_ID' >&2; exit 2;; esac
case "$POLL_SECONDS:$TIMEOUT" in *[!0-9:]*) echo 'invalid timeout setting' >&2; exit 2;; esac
mkdir -p "$RUNTIME_DIR" "$ACK_DIR"
active=
active_crl=
nginx_pid=

cleanup() {
  if [ -n "$nginx_pid" ]; then
    kill -TERM "$nginx_pid" 2>/dev/null || true
    wait "$nginx_pid" 2>/dev/null || true
  fi
}
trap cleanup EXIT
trap 'exit 0' INT TERM HUP
atomic_ack() {
  generation=$1 server_serial=$2 client_serial=$3
  target="$ACK_DIR/generation-$generation"
  tmp="$ACK_DIR/.generation-$generation.tmp.$$"
  printf 'generation=%s\nserver_serial=%s\nclient_serial=%s\n' "$generation" "$server_serial" "$client_serial" > "$tmp"
  chmod 0644 "$tmp"
  mv -f "$tmp" "$target"
}
valid_generation() {
  case "$1" in ''|*[!0-9]*) return 1;; esac
  [ -d "$IDENTITY_DIR/generation-$1" ] &&
    [ -s "$IDENTITY_DIR/generation-$1/$PROXY_ID.crt" ] &&
    [ -s "$IDENTITY_DIR/generation-$1/$PROXY_ID.key" ]
}
serial_of() { "$OPENSSL" x509 -in "$1" -noout -serial | cut -d= -f2 | tr '[:lower:]' '[:upper:]'; }
probe_paths() {
  case "$PROXY_ID" in
    cholonet) printf '%s\n' /__payment_security_peer_probe/costa /__payment_security_peer_probe/sierra /__payment_security_peer_probe/oriente ;;
    *) printf '%s\n' /__payment_security_peer_probe/cholonet ;;
  esac
}
server_proof() {
  handshake=$("$TIMEOUT_BIN" "$TIMEOUT" "$OPENSSL" s_client -connect 127.0.0.1:8443 -servername "$PROXY_ID" \
    -verify_hostname "$PROXY_ID" -verify_return_error -CAfile /trust/ca.crt \
    -cert "$RUNTIME_DIR/certificate.pem" -key "$RUNTIME_DIR/private-key.pem" \
    -showcerts </dev/null 2>/dev/null) || return 1
  leaf=$(printf '%s\n' "$handshake" |
    awk '/-----BEGIN CERTIFICATE-----/{capture=1} capture{print} /-----END CERTIFICATE-----/{exit}')
  serial=$(printf '%s\n' "$leaf" | "$OPENSSL" x509 -noout -serial 2>/dev/null) || return 1
  printf '%s\n' "${serial#*=}" | tr '[:lower:]' '[:upper:]'
}
client_proofs() {
  for path in $(probe_paths); do
    serial=$("$CURL" --silent --show-error --fail --max-time "$TIMEOUT" "http://127.0.0.1:18080$path" 2>/dev/null) || return 1
    serial=$(printf '%s' "$serial" | tr -d '\r\n' | tr '[:lower:]' '[:upper:]')
    case "$serial" in ''|*[!0-9A-F]*) return 1;; esac
    [ "$serial" = "$expected_client" ] || return 1
  done
}

while :; do
  if [ -n "$nginx_pid" ] && ! kill -0 "$nginx_pid" 2>/dev/null; then
    echo 'Nginx exited before the proxy could serve traffic' >&2
    exit 1
  fi
  if [ ! -s "$CRL" ]; then
    echo 'retired certificate CRL is missing or empty' >&2
    exit 1
  fi
  crl_digest=$($SHA256SUM "$CRL" | awk '{print $1}') || exit 1
  case "$crl_digest" in ''|*[!0-9a-fA-F]*) echo 'could not fingerprint retired certificate CRL' >&2; exit 1;; esac
  if [ -r "$IDENTITY_DIR/current" ]; then
    generation=$(cat "$IDENTITY_DIR/current")
    if valid_generation "$generation" && { [ "$generation" != "$active" ] || [ "$crl_digest" != "$active_crl" ]; }; then
      directory="$IDENTITY_DIR/generation-$generation"
      expected_server=$(serial_of "$directory/$PROXY_ID.crt") || expected_server=
      expected_client=$(serial_of "$directory/$PROXY_ID.crt") || expected_client=
      if [ -n "$expected_server" ]; then
        # A prior process may have stopped between creating and publishing either symlink.
        rm -f "$RUNTIME_DIR/certificate.new" "$RUNTIME_DIR/private-key.new"
        ln -s "$directory/$PROXY_ID.crt" "$RUNTIME_DIR/certificate.new"
        ln -s "$directory/$PROXY_ID.key" "$RUNTIME_DIR/private-key.new"
        mv -f "$RUNTIME_DIR/certificate.new" "$RUNTIME_DIR/certificate.pem"
        mv -f "$RUNTIME_DIR/private-key.new" "$RUNTIME_DIR/private-key.pem"
        if "$NGINX" -t; then
          if [ -n "$nginx_pid" ]; then
            "$NGINX" -s reload
          else
            "$NGINX" -g 'daemon off;' & nginx_pid=$!
            # The bounded handshake below retries until the listener is ready.
          fi
          active=$generation
          active_crl=$crl_digest
        else
          sleep "$POLL_SECONDS"
          continue
        fi
      fi
    fi
    if [ -n "$active" ] && [ "$generation" = "$active" ]; then
      server_serial=$(server_proof || true)
      case "$server_serial" in ''|*[!0-9A-F]*) server_serial=;; esac
      if [ -n "$server_serial" ] && [ "$server_serial" = "$expected_server" ] && client_proofs; then
        atomic_ack "$generation" "$server_serial" "$expected_client"
        [ "$ONCE" != 1 ] || exit 0
      else
        attempts=$((attempts + 1))
        if [ "$MAX_ATTEMPTS" -gt 0 ] && [ "$attempts" -ge "$MAX_ATTEMPTS" ]; then exit 1; fi
      fi
    fi
  fi
  sleep "$POLL_SECONDS"
done
