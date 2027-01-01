#!/bin/sh
# Run only in the synthetic payment-security profile, with one coordinator.
set -eu
STATE=${ROTATION_STATE:-/state}
IDENTITIES=${PAYMENT_IDENTITIES_DIR:-/identities}
PROXIES=${ROTATION_PROXIES:-cholonet,bank-costa,bank-sierra,bank-oriente}
POLL=${PAYMENT_ROTATION_POLL_SECONDS:-60}
RENEW=${PAYMENT_ROTATION_RENEW_BEFORE_SECONDS:-604800}
ROTATION=$(dirname "$0")/rotation.sh
case "$POLL:$RENEW" in *[!0-9:]*) exit 2;; esac
[ "$POLL" -gt 0 ] && [ "$RENEW" -ge 0 ] && [ "$RENEW" -lt 2592000 ] || exit 2

needs_renewal() {
    if [ -f "$STATE/pending" ] && [ -n "$(cat "$STATE/pending")" ]; then
        return 0
    fi
    generation=$(cat "$STATE/current") || return 0
    case "$generation" in ''|*[!0-9]*) return 0;; esac
    oldifs=$IFS; IFS=,
    for proxy in $PROXIES; do
        if ! openssl x509 -in "$IDENTITIES/$proxy/generation-$generation/$proxy.crt" \
                -checkend "$RENEW" -noout >/dev/null 2>&1; then
            IFS=$oldifs
            return 0
        fi
    done
    IFS=$oldifs
    return 1
}

while :; do
    if needs_renewal; then
        sh "$ROTATION" rotate
        sh "$ROTATION" retire
    fi
    [ "${1:-}" != --once ] || break
    sleep "$POLL"
done
