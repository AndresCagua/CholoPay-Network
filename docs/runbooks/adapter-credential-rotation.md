# Local synthetic adapter credential rotation (T4 / S4)

This is an opt-in local demonstration of file-backed HMAC rotation. The Compose profile maps one bank-to-network scope and separate network-to-bank receiver scopes to synthetic payment consumers. It is not a credential distributor or proof of production continuity. Managed files contain `active` and `previous` hex strings; never print or copy their contents. Manual runs should use an owner-controlled directory outside the repository.

## Initialize and test manually

```sh
install -d -m 0700 /var/lib/cholonetwork/adapter-credentials
python3 infra/scripts/rotate-adapter-credentials.py init --directory /var/lib/cholonetwork/adapter-credentials --scopes bank-to-network,network-to-costa,network-to-sierra,network-to-oriente --grace 300
```

Each scope gets its own `<scope>.json` (mode 0600) and hidden owner-only schedule record. `init` is idempotent for valid managed state: it preserves existing keys and schedules, initializes missing scopes, repairs a missing schedule for a valid credential with a fresh bounded grace, and restores a missing key only when a valid pending transition exists. It refuses malformed or inconsistent state without overwriting existing keys. Compose invokes `init` on every start, so partial multi-scope initialization can resume safely. `tick` is idempotent before its scheduled due time. At each due time it generates a new key, atomically replaces that scope's JSON with the new active and old active as previous, and schedules the next transition. At the next due transition, the older previous key is retired by replacement. The schedule's pending transition permits recovery after a crash between schedule and credential-file replacement. Corrupt or unsafe managed state fails closed. Keep the grace longer than the maximum peer reload and request-in-flight window.

## Actual scheduler example (systemd timer)

Install the script at a root-owned fixed path such as `/usr/local/libexec/rotate-adapter-credentials.py`; keep the key directory separately managed and owner-only. Configure a service and timer (adjust the directory and interval to the deployment):

```ini
# /etc/systemd/system/cholonetwork-adapter-credentials.service
[Unit]
Description=Reconcile local synthetic adapter credentials
[Service]
Type=oneshot
User=root
UMask=0077
ExecStartPre=/usr/bin/python3 /usr/local/libexec/rotate-adapter-credentials.py init --directory /var/lib/cholonetwork/adapter-credentials --scopes bank-to-network,network-to-costa,network-to-sierra,network-to-oriente --grace 300
ExecStart=/usr/bin/python3 /usr/local/libexec/rotate-adapter-credentials.py tick --directory /var/lib/cholonetwork/adapter-credentials --grace 300
NoNewPrivileges=yes
ProtectSystem=strict
ProtectHome=yes
ReadWritePaths=/var/lib/cholonetwork/adapter-credentials
```

```ini
# /etc/systemd/system/cholonetwork-adapter-credentials.timer
[Unit]
Description=Scheduled adapter credential reconciliation
[Timer]
OnBootSec=30s
OnUnitActiveSec=30s
Persistent=true
[Install]
WantedBy=timers.target
```

Enable with `systemctl daemon-reload && systemctl enable --now cholonetwork-adapter-credentials.timer`. Polling more frequently than the grace is harmless. For multiple hosts, run exactly one writer for each shared directory; flock serializes writers on a local filesystem. Do not assume flock semantics on arbitrary network filesystems. Bind/mount the credential directory read-only into peers; atomic rename must be visible in their mounted directory. A real deployment still needs a verified reload/read strategy and a compatible HMAC verifier accepting both keys during overlap.

## Opt-in synthetic Compose runtime

The isolated `payment-credentials` profile is an executable synthetic configuration. It runs a rotation container and wires `payment-credentials-data` read-only into the network and bank payment consumers. The rotation container mounts this script read-only, idempotently initializes or resumes all four scopes on every startup, then runs `tick` every 30 seconds. Its 60-second default grace keeps the active/previous overlap before the next scheduled issuance retires the older key. The rotation writer uses GID 10001 for credential files; the bank-core consumers join that group. See [payment-credentials-rotation.md](payment-credentials-rotation.md) for the exact scope map and file permissions. Never attach the named volume to production services or store production credentials in it.

Inspect the effective merged profile without starting containers:

```sh
docker compose -f infra/compose.yaml -f infra/compose.payment-credentials.yaml --profile payment-credentials config
```

It can be combined with the independent mutual-transport demo without editing that overlay:

```sh
docker compose -f infra/compose.yaml -f infra/compose.payment-security.yaml -f infra/compose.payment-credentials.yaml --profile payment-security --profile payment-credentials config
```

The profile is wired to the payment application consumers. `infra/tests/test_payment_credential_overlay.py` verifies the effective environment and read-only mounts; Go and Java tests cover active/previous key handling. These are configuration and component checks only; live Compose runtime and production continuity remain unverified. A production deployment still needs explicit secure distribution, peer reload/read behavior, and a compatible verifier accepting both keys during overlap.

## Controlled demo and acceptance

Use only temporary directories and synthetic values:

```sh
python3 -m unittest discover -s infra/tests -p test_rotate_adapter_credentials.py -v
```

The rotation tests exercise initialization, independent scope keys, overlap, due-time retirement/replacement, restart-safe idempotence, malformed-state refusal, and private file permissions. The Compose acceptance test checks consumer mapping and volume permissions without starting services. Run it with `python3 infra/tests/test_payment_credential_overlay.py`. Do not use real credentials, production directories, or actual payment/network actions. Certificate rotation and mutual TLS are a separate unit.
