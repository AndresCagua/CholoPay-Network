# Synthetic HMAC credential rotation

This opt-in Compose overlay demonstrates file-backed HMAC rotation across the local network and bank consumers. It is a synthetic configuration profile, not evidence of production rollout or TLS certificate rotation.

## Quick verification

Run the configuration acceptance test without starting services:

```sh
python3 infra/tests/test_payment_credential_overlay.py
```

It verifies the effective Compose environment and read-only mounts for every consumer, alongside the existing opt-in profile checks.

## Consumer map

| Scope | Signer / writer | Verifier / consumer |
| --- | --- | --- |
| `bank-to-network` | Each bank's outbound adapter | Network instruction and orchestration handlers |
| `network-to-costa` | Network receiver-credit dispatcher | Costa bank adapter authenticator |
| `network-to-sierra` | Network receiver-credit dispatcher | Sierra bank adapter authenticator |
| `network-to-oriente` | Network receiver-credit dispatcher | Oriente bank adapter authenticator |

The overlay mounts the shared credential volume read-only in `network`, `bank-core`, `bank-core-sierra`, and `bank-core-oriente`. `BANK_RECEIVER_KEY_FILES` maps each receiver UUID to its network-to-bank file. The rotation service is the only writer; its default grace is 60 seconds and it checks every 30 seconds.

The writer runs as UID 0/GID 10001. Credential files are owner-root, group-10001, mode `0640`; the directory is mode `0750`. Bank containers join group 10001, while schedules and the lock remain owner-only (`0600`). The rotation health check refuses readiness unless these permissions and group IDs match.

## Limits and safe use

- Use only with an isolated synthetic Compose project; do not attach it to production or shared payment networks.
- The configuration test does not start Compose services or prove live deployment behavior.
- Existing Go and Java key-file tests cover consumer key handling; this profile test covers their Compose wiring.
