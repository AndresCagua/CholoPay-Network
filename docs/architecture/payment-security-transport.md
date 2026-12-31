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

The initial synthetic CA and leaf certificates expire after 30 days. The intended
renewal threshold is 7 days before expiry. During a future controlled transition,
trust must accept both generations; the prior generation may be retired only
after every proxy has reloaded and a health check confirms it is serving the new
generation. The current Compose profile has no authorized mechanism to reload all
proxy processes and verify that generation. Therefore automated renewal,
distribution, switchover, and retirement are not demonstrated. The workflow must
fail closed rather than replace active credentials or retire the prior generation
without that proof. No container-control socket or privileged reload path is
provided. Production deployment requires a separately authorized and verified
reload/health mechanism.

## Verification and exact gaps

Effective Compose configuration and shell syntax were checked. The local
`nginx:1.28-alpine` image is available, but the authorized no-network Nginx
syntax check with generated certificate fixtures was blocked by the execution
safety layer when it encountered the synthetic temporary CA key path; no
container validation command completed. Do not pull images or start Compose in
the worker. The parent should run the profile in the isolated runner and verify:
valid certificate-based health/functional calls, rejection without a client
certificate, Costa-to-Sierra representative command delivery, and inability to
reach another side's backend or the app-side plaintext listener over the TLS
link.

The Nginx ingress overwrites `X-Transport-Peer` based on verified certificate
identity, but the application layer does not consume that header in the current
allowed implementation surfaces. HMAC remains the application's existing
authorization mechanism. Therefore this profile demonstrates proxy-boundary
peer authentication and mapping, not application-level authorization based on
transport identity. Closing that app-level identity-consumption gap requires
an application change outside the delegated edit surfaces. No runtime mTLS,
unauthenticated rejection, or financial acceptance result is claimed.

## Rollback

Stop the isolated opt-in project and restart using only `infra/compose.yaml`.
Do not reuse synthetic credential volumes for another profile or environment.
The baseline Compose and financial state are not changed by this profile.
