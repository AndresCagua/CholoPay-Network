# Synthetic payment-security transport profile (S3)

This opt-in profile is synthetic local transport evidence, not a production
guarantee or financial acceptance. Mutual TLS is a separate control from
existing HMAC requirements, OIDC, message signing, and application authorization.
The baseline `infra/compose.yaml` is unchanged.

## Entry point and credentials

Always use the two Compose files explicitly (the security file is an override,
not a standalone include):

```sh
docker compose -f infra/compose.yaml -f infra/compose.payment-security.yaml --profile payment-security config --quiet
docker compose -f infra/compose.yaml -f infra/compose.payment-security.yaml --profile payment-security up --build
```

The profile generates its synthetic root and unique `cholonet`, `bank-costa`,
`bank-sierra`, and `bank-oriente` identities at startup. Credentials are not
baked into images or checked in. Each proxy receives only its own identity
volume and a separate shared volume containing the public CA certificate; only
the initializer mounts the CA-private-key volume. Startup rejects an already
initialized trust volume rather than reusing credentials. Use a new isolated
Compose project and fresh volumes for a test run. These credentials are not for
production.

## Boundary and policy

CholoNet-to-bank delivery is routed through the CholoNet proxy's per-bank path,
then over mTLS to the matching bank proxy, which forwards only to its own bank
backend. Bank-to-CholoNet calls use a bank-local HTTP listener that forwards
with that bank's unique client identity to CholoNet's mTLS listener. Certificate
verification is required in both directions; unknown client subjects fail
closed. Nginx uses the verified client subject to map `CN=bank-costa`,
`CN=bank-sierra`, and `CN=bank-oriente` to explicit peer IDs, and overwrites
`X-Transport-Peer` instead of forwarding any caller-supplied value as identity.
Bank proxy ingress maps only the CholoNet certificate. Existing HMAC environment
settings are not removed or replaced.

The HTTP egress listeners bind to fixed addresses on the applicable app-side
network only (CholoNet `172.30.10.2:8083`, Costa `172.30.11.2:8081`, Sierra
`172.30.12.2:8081`, Oriente `172.30.13.2:8081`) and allow only the designated
app's static source address; they are not listening on the shared
proxy-to-proxy TLS link. Gateway is explicitly denied by those source ACLs.
Nginx ingress listeners use TLS with required client certificates. The overlay
uses `!override` for service network sets and `!reset` for published bank
ports. The network and banks do not share an app network; each bank backend
network is distinct. Each DB is attached only to its owning app/backend network,
so neither gateway nor another service on the baseline default/internal network
can directly reach a protected backend DB. Gateway retains its baseline
networks and joins bank app networks for the existing bank-to-gateway
application dependency; the source ACLs prevent it from invoking bank egress
listeners as a proxy identity.

Bank-to-CholoNet directory calls, bank-to-network QR participant calls, and
bank-to-bank QR owner calls are explicitly disabled in this profile by empty
base URLs/routes and tokens. They are not asserted as mTLS-protected paths.

## Synthetic certificate renewal (S4)

The synthetic CA and leaf certificates use a 30-day lifetime and a 7-day renewal threshold. The protected profile implements Compose-contained renewal, distribution, polling/reload, per-proxy health acknowledgement, grace overlap, interrupted-renewal recovery and CRL enforcement. `odd/tasks/issue-49-payment-security.md` L33 (`job-23`) and L41 (`job-50`) record successful isolated runtime acceptance, including changed server/client leaf serials and rejection of retired material. This is profile-specific synthetic evidence; it does not establish a production certificate service or operational SLO.

## Verification and exact gaps

Runtime acceptance is recorded in the issue-49 task, not re-executed during this documentation-only reconciliation. The evidence covers certificate-based paths, rejection without a client certificate at the three bank proxies, direct-route denial, representative delivery, generation changes, grace and retired-CRL rejection. The acceptance remains limited to its isolated Compose fixture and recorded scenarios.

The Nginx ingress overwrites `X-Transport-Peer` based on verified certificate identity, but the application layer does not consume that header as its authorization mechanism. HMAC/application authorization remains distinct. T17 also has local RED/GREEN and native-review evidence, but its independent verifier ran zero probes after setup failed (`issue-49-payment-security.md` L40/L42/L43). Therefore this profile demonstrates the accepted proxy/network boundary and its recorded runtime tests, not independent T17 verification, global application authorization, production readiness, financial acceptance or certification.

## Rollback

Stop the isolated opt-in project and restart using only `infra/compose.yaml`.
Do not reuse synthetic credential volumes for another profile or environment.
The baseline Compose and financial state are not changed by this profile.
