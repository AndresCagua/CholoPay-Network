# P24 — PR #48 Review Follow-up

Approved issue: #46. Foundation: PR #48 at `d3becd8`; dependent experience and acceptance: PR #47. Preserve the main worktree, independently verified PR #47 changes, and the explicit no-merge/no-new-review boundary.

## Specs

- **S1:** «ya estan las reviews de codeRabbit a la PR 1 porfa revisa, corrige»
- **S2:** «y donde tu crees que es mejor subirla ???»
- **S3:** «en la PR de fundamentos ya no vamos a hacer triger de revisiones de codeRabbit, la norma del proyecto es una revisión por PR por lo que cuando se termine todo de la PR 2 ahi haces trguer manual para esa PR y paras para esperar la respuesta»

Product boundaries remain in `odd/tasks/p24-wallet-auth-qr-directo.md`. The review is evidence, not authority; independently reproduce a finding before editing and preserve existing user-facing contracts.

## Tasks

- **T1 · S1 · Foundation QR/ledger bank · Partial · Commit: `f9e4606`** Verify the remote-owner QR and cursor findings; retain balance safety and legacy contracts. Assess the migration finding before changing any published migration checksum.
- **T2 · S1 · Foundation Network fixture · Verified · Commit: `f6eb483`** Verify the reported settlement regression with an isolated PostgreSQL integration run, not a unit-only run.
- **T3 · S1 · Foundation operator browser delivery · Partial · Commit: `9db588c`** Verify the single-use OIDC callback lifecycle and callback availability on the built Nginx image.
- **T4 · S1 · Flutter foundation vs experience · Partial · Commit: `9e08303`** Verify which findings are cured by the existing dependent commit, close real SDK/build or foundation compatibility gaps, keep Android acceptance separate.
- **T5 · S2–S3 · Branch placement, final verification and review · Pending · Commit: —** Publish foundation fixes to #48 without another CodeRabbit request; verify and publish #47 with its updated base and acceptance evidence, send exactly one manual request there after completion, then stop and wait. Do not merge either PR.

## Log

- **L1:** «ya estan las reviews de codeRabbit a la PR 1 porfa revisa, corrige y donde tu crees que es mejor subirla ???»
- **L2:** GitHub returned nine inline findings and 14 minor observations on #48. #47 has terminal interbank acceptance proved at `f31957f`; Android work continues in an isolated test scope. Flutter wallet API paths are still legacy in `d3becd8` and OIDC on `f31957f`; the SDK/image mismatch is present in both snapshots.
- **L3:** «dale me parece bien, en la PR de fundamentos ya no vamos a hacer triger de revisiones de codeRabbit, la norma del proyecto es una revisión por PR por lo que cuando se termine todo de la PR 2 ahi haces trguer manual para esa PR y paras para esperar la respuesta»
- **L4:** Flutter foundation `9e08303`: RED job-15 confirmed both wrong endpoints; job-16 passed host tests/analysis and built Flutter 3.38.9. Job-19 caught host `.dart_tool` copied into the image; job-21 proved cache exclusion, passed 29 tests and analysis in Docker. This does not cover device recovery. Network job-20 reproduced missing `network_participant`; job-22 passed the targeted test and all Network suites with real PostgreSQL after the fixture correction in `f6eb483`. Worker verified two callback helper tests and direct `/oidc/callback` HTTP 200 from the built operator Nginx image; not a rendered React lifecycle test. Remote QR worker confirmed the existing terminal path only covers dynamic expiry; extending it to static invalidity requires a cross-service contract change. Job-23 confirmed 400 on the legacy movement page-2 cursor. After the fix, job-24 passed movement page 2, journal page 2 and cursor scope isolation, then failed the existing tampered-token expectation (expected 401, observed 404 `account_not_found`); baseline comparison is needed before changing any auth behavior.
- **L5:** «Averigua en internet, obviamente de la información que esté disponible, que es lo que se hace en estos casos en la vida real en los grandes bancos en especial en ecuador, lo aplica y me lo indicas para saber». «No estoy seguro todo eso lo ha hecho la IA averigua».
- **L6:** [BCE-GG-007-2026](https://www.bce.fin.ec/wp-content/uploads/BCE/resoluciones/BCE-GG-007-2026.pdf#page=8), articles 8 and 11: beneficiary credential lookup (ACMT) is separate from accept/reject payment status (PACS.002). [Deuna](https://soporte.deunaapp.com/hc/es-419/articles/21991910485268--Qu%C3%A9-hago-si-pagu%C3%A9-a-un-comercio-o-a-una-cooperativa-pero-no-les-llega-la-notificaci%C3%B3n-de-confirmaci%C3%B3n) covers checking the last transaction after missing confirmation, not internal reservation sequencing. For CholoPay, a new remote static QR attempt must pass owner validation before reserving; an unavailable owner yields a retryable failure with no reservation, not a rejection. Existing attempts retain their replay and reconciliation path. V28 was introduced by `3150695`.
- **L7:** Read-only Flyway logs from the stopped local Costa, Sierra and Oriente bank containers each show `Successfully applied 1 migration ... now at version v28` on 2026-12-30 at 00:18:54–55 UTC. The existing databases and V28 checksum are preserved; fixing the low-float bootstrap requires a compatible follow-up, not rewriting V28 or repairing/resetting Flyway. Job-25 confirmed the prior 404 for a tampered legacy token on both snapshots with real PostgreSQL and passed the full PublicAccountIntegrationTest and ordinary Maven suite. Cursor fix `f9e4606`. New remote QR validation is in progress.
