# 0002. Double-entry ledger; invariants enforced in the application AND the database

**Status:** Accepted

## Context
A single "balance" column that is incremented and decremented cannot explain itself: if it is wrong,
there is no record of why. Application checks alone are also not enough: a bug, a future code path,
or a manual SQL session can bypass them.

## Decision
- Every money movement is a `ledger_transaction` with ≥ 2 `ledger_entries` (DEBIT/CREDIT, positive
  amount), and Σ debits = Σ credits. Customer accounts are LIABILITY (the bank owes the customer);
  `SYSTEM_CASH` is an ASSET. Deposit ₹X: DEBIT SYSTEM_CASH, CREDIT customer.
- `accounts.balance` is a cache, updated in the same transaction; each entry stores `balance_after`.
- Each invariant has two guards:

| Invariant | Application | Database |
|---|---|---|
| Balanced, ≥ 2 entries | `LedgerEngine` refuses | deferred constraint trigger at COMMIT |
| No overdraft | checked after locking | `CHECK (overdraft_allowed OR balance >= 0)` |
| Immutable history | no update/delete methods | triggers + app role lacks UPDATE/DELETE |

## Consequences
- The database is the last line of defence: tests insert unbalanced/overdrawn/edited rows directly
  and prove PostgreSQL rejects them.
- The trigger is `DEFERRABLE INITIALLY DEFERRED` so entries can be inserted one by one and checked once,
  at COMMIT. Cost: it is a row-level trigger, so the sum is re-checked once per inserted row
  (3 small indexed queries for a 2-entry transaction). Cheap, and could be deduplicated if it ever mattered.
- Two places to change when a rule changes (deliberate redundancy).

## Alternatives rejected
- Single-entry balance updates: no audit trail, no way to detect drift.
- App-only validation: one missed code path corrupts money silently.
