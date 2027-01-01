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

## Synthetic mTLS rotation

The `payment-security` profile has a separate certificate coordinator. It checks leaf expiry every 60 seconds and starts renewal seven days before expiry. `PAYMENT_ROTATION_POLL_SECONDS` changes the check interval; `PAYMENT_ROTATION_RENEW_BEFORE_SECONDS` changes the expiry threshold. `ROTATION_GRACE_SECONDS` controls the grace period (300 seconds by default). Keep one coordinator per project: it is the sole writer of certificate generations and revocation state. This profile does not rotate the root CA.

Each proxy mounts only its own identity volume, read-only, and writes to its own acknowledgement volume. The coordinator distributes the next generation and accepts acknowledgements only when the proxy has observed the expected serial in both roles: the leaf it serves and the client leaf the upstream receives. Keep the previous generation available until every proxy has acknowledged and the configured grace period has elapsed. A pending generation is resumed, not replaced with a new generation after restart. The issuer's signed certificate revocation list (CRL) is the rejection mechanism for retired leaves: proxies load it for both inbound client authentication and outbound server verification. The rotation profile does not revoke HMAC credentials through the CRL.

Check effective Compose wiring without starting services:

```sh
python3 infra/tests/test_payment_security_cert_rotation.py
```

The live acceptance fixture starts only project-owned synthetic services using the real proxy configuration. It verifies direct-route denial, delivery through the proxies, both leaf roles, the grace boundary, and retired-leaf rejection:

```sh
python3 infra/tests/test_payment_security_mtls_runtime.py --render-check
python3 infra/tests/test_payment_security_mtls_runtime.py --runtime
```

Runtime mode requires an authorized Docker daemon and a free private IPv4 block for the fixture networks. Set `PAYMENT_FIXTURE_SUBNET_BLOCK` if the default `10.253.240.0/20` overlaps local routes. The fixture uses Docker-managed credential volumes and publishes no host ports. Do not mount host key files or reuse production credentials.

## Limits and safe use

- Use only with an isolated synthetic Compose project; do not attach it to production or shared payment networks.
- The configuration test does not start Compose services or prove live deployment behavior.
- Existing Go and Java key-file tests cover consumer key handling; this profile test covers their Compose wiring.
