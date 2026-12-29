# CholoPay Web Design System

Source-backed system for new design directions. Values below come from `web/bank-costa/app/styles.css`; no values are invented as project tokens.

## Colors

| Token | Value | Use | Source |
|---|---|---|---|
| `--ink` | `#17211f` | Primary text and dark emphasis | `web/bank-costa/app/styles.css` |
| `--muted` | `#6c7c77` | Secondary text and labels | `web/bank-costa/app/styles.css` |
| `--line` | `#dce7e2` | Dividers and control borders | `web/bank-costa/app/styles.css` |
| `--surface` | `#ffffff` | Cards and panels | `web/bank-costa/app/styles.css` |
| `--background` | `#f3f7f5` | Page background | `web/bank-costa/app/styles.css` |
| `--accent` | `#0d7a63` | Primary action and active state | `web/bank-costa/app/styles.css` |
| `--accent-soft` | `#dff4ed` | Soft active/status surfaces | `web/bank-costa/app/styles.css` |

Observed component colors (not named custom properties): `#f8fbfa` (participants panel), `#e8eeeb` (secondary button), `#a32828` (error text), and `white` (controls). Source: `web/bank-costa/app/styles.css`.

## Typography

| Role | Observed value | Source |
|---|---|---|
| Body family | `Arial, Helvetica, sans-serif` | `web/bank-costa/app/styles.css` |
| Body text | `16px`, `line-height: 1.6` | `web/bank-costa/app/styles.css` |
| H1 | `clamp(32px, 5vw, 52px)`, `letter-spacing: -.04em` | `web/bank-costa/app/styles.css` |
| H2 | `22px`; card H2 `20px` | `web/bank-costa/app/styles.css` |
| H3 | `15px` | `web/bank-costa/app/styles.css` |
| Labels | `12px`, `font-weight: 700`, `letter-spacing: .09em`, uppercase | `web/bank-costa/app/styles.css` |
| Small supporting text | `11px`–`13px` | `web/bank-costa/app/styles.css` |
| Amount emphasis | `24px`, `font-weight: 700` | `web/bank-costa/app/styles.css` |
| Identifiers | `monospace`, `12px` | `web/bank-costa/app/styles.css` |

## Spacing

Observed values, not named tokens: `6px`, `8px`, `9px`, `10px`, `11px`, `12px`, `13px`, `14px`, `15px`, `16px`, `18px`, `20px`, `22px`, `24px`, `28px`, `30px`, `32px`, `36px`, `48px`, `56px`, and `72px`. Use the existing component rhythm rather than inventing a new named scale. Source: `web/bank-costa/app/styles.css`.

## Radius

Observed values, not named tokens: `8px`, `12px`, `14px`, `18px`, and `999px` for pill badges. Source: `web/bank-costa/app/styles.css`.

## Shadows

| Component | Observed value | Source |
|---|---|---|
| Transfer card | `0 10px 30px rgba(31, 75, 62, .07)` | `web/bank-costa/app/styles.css` |

## Motion

No transition, animation, easing, or duration token was found in the source. New QR states must remain understandable without motion and respect `prefers-reduced-motion`; motion is not needed to explain the transaction lifecycle.

## Component rules

- Use one white, bordered card for a meaningful task; avoid nesting cards around individual fields.
- Use the muted uppercase label treatment for short control labels and the ink/accent hierarchy for action and status.
- Use the `--accent`/`--accent-soft` pairing for active or pending state, always with readable text; do not encode state by color alone.
- Keep amounts prominent and identifiers in monospace with wrapping enabled.
- Existing controls use 8px radii; larger cards use 14px or 18px radii. Primary actions use the accent fill and white text; secondary actions use `#e8eeeb` with ink text.
- Existing source does not define a focus token. New controls must provide a visible keyboard focus indicator using the established accent, with contrast checked against the actual surface.
- Responsive source stacks header, amount, and participant rows under 640px and keeps the timeline readable; preserve all essential transaction details on narrow screens.
