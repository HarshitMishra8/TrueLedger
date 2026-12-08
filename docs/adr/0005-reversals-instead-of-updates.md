# 0005. Immutable ledger; corrections are reversal transactions

**Status:** Accepted

## Context
Money was sent to the wrong account. Editing or deleting the original entry would fix the balance
but destroy the evidence: auditors, customers and reconciliation can no longer see what happened.

## Decision
- Ledger rows are insert-only: `BEFORE UPDATE OR DELETE` triggers raise, the app's DB role has only
  SELECT/INSERT on ledger tables, and the JPA entities are `@Immutable`.
- A correction is a new `REVERSAL` transaction whose entries mirror the original (each DEBIT becomes
  a CREDIT and vice versa), linked by `reverses_transaction_id`.
- ADMIN only. A transaction can be reversed at most once: checked after taking the account locks,
  with `UNIQUE (reverses_transaction_id)` as the backstop (409 `TRANSACTION_ALREADY_REVERSED`).
- A reversal cannot itself be reversed (to redo, post a new transaction). Reversals obey the same
  rules as any posting: no overdraft (if the money was already spent → 422), closed accounts blocked.

## Consequences
- Full history: the statement shows the deposit and its reversal.
- Reversal can fail for lack of funds; a real bank would then need a collections process (out of scope).

## Alternatives rejected
- UPDATE/DELETE with an audit table: the audit table becomes the real ledger, with weaker guarantees.
- Partial reversals: useful (refund ₹100 of ₹500) but not needed in v1; a new transaction covers it.
