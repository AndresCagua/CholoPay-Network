#!/bin/sh
# Synthetic certificate generation coordinator. Each proxy gets its own identity volume.
set -eu
umask 077
STATE=${ROTATION_STATE:-/state}
PROXIES=${ROTATION_PROXIES:-cholonet,bank-costa,bank-sierra,bank-oriente}
CA_DIR=${PAYMENT_CA_DIR:-/ca}
TRUST_DIR=${PAYMENT_TRUST_DIR:-/trust}
IDENTITIES=${PAYMENT_IDENTITIES_DIR:-/identities}
ACKS=${ROTATION_ACKS:-/acks}
GRACE=${ROTATION_GRACE_SECONDS:-300}
NOW=${ROTATION_NOW:-$(date +%s)}
mkdir -p "$STATE"
atomic() {
  target=$1 value=$2
  mkdir -p "$(dirname "$target")"
  tmp="$target.tmp.$$"
  printf '%s\n' "$value" > "$tmp"
  chmod 0600 "$tmp"
  mv "$tmp" "$target"
}
read_num() { [ -f "$1" ] && cat "$1" || printf '%s' "$2"; }
complete_generation() {
  directory=$1
  oldifs=$IFS; IFS=,
  for identity in $PROXIES; do
    [ -s "$directory/$identity.crt" ] && [ -s "$directory/$identity.key" ] || { IFS=$oldifs; return 1; }
  done
  IFS=$oldifs
}
serial_for() { openssl x509 -in "$1" -noout -serial | cut -d= -f2 | tr 'a-f' 'A-F'; }
distribute() {
  generation=$1 final="$STATE/generation-$1"
  oldifs=$IFS; IFS=,
  for identity in $PROXIES; do
    volume="$IDENTITIES/$identity"
    mkdir -p "$volume"
    if [ ! -d "$volume/generation-$generation" ]; then
      stage="$volume/.generation-$generation.tmp.$$"
      mkdir "$stage"
      cp "$final/$identity.crt" "$stage/$identity.crt"
      cp "$final/$identity.key" "$stage/$identity.key"
      chmod 0444 "$stage/$identity.crt"
      chmod 0400 "$stage/$identity.key"
      mv "$stage" "$volume/generation-$generation"
    fi
  done
  for identity in $PROXIES; do atomic "$IDENTITIES/$identity/current" "$generation"; done
  IFS=$oldifs
}
generate() {
  generation=$1
  final="$STATE/generation-$generation"
  if ! complete_generation "$final"; then
    stage="$STATE/.generation-$generation.tmp.$$"
    mkdir "$stage"
    oldifs=$IFS; IFS=,
    for identity in $PROXIES; do
      openssl req -new -newkey rsa:2048 -nodes -subj "/CN=$identity-generation-$generation" \
        -keyout "$stage/$identity.key" -out "$stage/$identity.csr" >/dev/null 2>&1
      printf 'extendedKeyUsage=serverAuth,clientAuth\nsubjectAltName=DNS:%s\n' "$identity" > "$stage/$identity.ext"
      openssl ca -batch -config "$CA_DIR/openssl.cnf" -in "$stage/$identity.csr" \
        -days 30 -extfile "$stage/$identity.ext" -out "$stage/$identity.crt" >/dev/null 2>&1
      chmod 0444 "$stage/$identity.crt"
      chmod 0400 "$stage/$identity.key"
    done
    IFS=$oldifs
    mv "$stage" "$final"
  fi
  distribute "$generation"
}
markers_current() {
  generation=$1
  oldifs=$IFS; IFS=,
  for proxy in $PROXIES; do
    [ "$(read_num "$IDENTITIES/$proxy/current" '')" = "$generation" ] || { IFS=$oldifs; return 1; }
  done
  IFS=$oldifs
}
proofs_ready() {
  generation=$1
  oldifs=$IFS; IFS=,
  for proxy in $PROXIES; do
    serial=$(serial_for "$STATE/generation-$generation/$proxy.crt") || { IFS=$oldifs; return 1; }
    proof="$ACKS/$proxy/generation-$generation"
    [ -f "$proof" ] && printf 'generation=%s\nserver_serial=%s\nclient_serial=%s\n' \
      "$generation" "$serial" "$serial" | cmp -s - "$proof" || { IFS=$oldifs; return 1; }
  done
  IFS=$oldifs
}
case "${1:-}" in
  init)
    if [ ! -f "$STATE/current" ]; then
      generate 0
      atomic "$STATE/retired" 0
      atomic "$STATE/current" 0
    fi
    ;;
  rotate)
    current=$(read_num "$STATE/current" 0)
    pending=$(read_num "$STATE/pending" '')
    if [ -z "$pending" ]; then
      pending=$((current + 1))
      atomic "$STATE/pending" "$pending"
      generate "$pending"
      atomic "$STATE/published-at" "$NOW"
      atomic "$STATE/current" "$pending"
    elif [ ! -d "$STATE/generation-$pending" ] || [ "$(read_num "$STATE/current" '')" != "$pending" ] || ! markers_current "$pending"; then
      generate "$pending"
      atomic "$STATE/published-at" "$NOW"
      atomic "$STATE/current" "$pending"
    fi
    ;;
  retire)
    pending=$(read_num "$STATE/pending" '')
    if [ -n "$pending" ] && [ "$(read_num "$STATE/current" '')" = "$pending" ] &&
       markers_current "$pending" && [ -s "$STATE/published-at" ] && proofs_ready "$pending"; then
      published=$(read_num "$STATE/published-at" '')
      if [ "$NOW" -ge "$published" ] && [ $((NOW - published)) -ge "$GRACE" ]; then
        old=$(read_num "$STATE/retired" '')
        if [ -n "$old" ] && [ "$old" != "$pending" ]; then
          sh "$(dirname "$0")/revoke.sh" "$STATE/generation-$old"
        fi
        atomic "$STATE/retired" "$pending"
        atomic "$STATE/pending" ''
      fi
    fi
    ;;
  *) echo 'usage: rotation.sh init|rotate|retire' >&2; exit 2 ;;
esac
