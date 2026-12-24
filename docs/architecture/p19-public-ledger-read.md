# P19 architecture note

The bank-core public ledger projection remains read-only. Customer access is checked against participant and token hash before account queries; cursor scope includes account and resource kind. CSV export serializes only the requested page.
