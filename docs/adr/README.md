# Architecture Decision Records

Short records of the decisions that shape TrueLedger: the context, what was decided, what it
costs, and what was rejected. Format: Michael Nygard's ADR template.

| # | Decision | Status |
|---|---|---|
| [0001](0001-money-as-integer-minor-units.md) | Money as integer paise, amounts as strings in the API | Accepted |
| [0002](0002-double-entry-with-database-enforced-invariants.md) | Double-entry ledger; invariants enforced in the app AND the database | Accepted |
| [0003](0003-pessimistic-ordered-locking.md) | Pessimistic locking, all accounts in one ordered query | Accepted |
| [0004](0004-idempotency-in-the-same-transaction.md) | Idempotency record in the same DB transaction as the posting | Accepted |
| [0005](0005-reversals-instead-of-updates.md) | Immutable ledger; corrections are reversal transactions | Accepted |
| [0006](0006-reconciliation-on-a-snapshot.md) | Reconciliation as SQL checks on a REPEATABLE READ snapshot | Accepted |
| [0007](0007-jwt-hs256-and-404-for-foreign-resources.md) | Stateless JWT (HS256); 404, not 403, for other people's resources | Accepted |
| [0008](0008-modular-monolith.md) | Modular monolith, package by feature | Accepted |
