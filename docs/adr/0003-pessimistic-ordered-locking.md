# 0003. Pessimistic locking: all involved accounts in one ordered query

**Status:** Accepted

## Context
Two ₹800 withdrawals from a ₹1,000 account, at the same time, at READ COMMITTED: both read ₹1,000,
both pass the funds check, both write. Result: -₹600, or a lost update. Transfers A→B and B→A that
lock "their" source first can deadlock.

## Decision
- Inside the service transaction, lock every involved account in **one** statement:
  `SELECT ... FROM accounts WHERE id IN (:ids) ORDER BY id FOR NO KEY UPDATE`
  (Hibernate's PESSIMISTIC_WRITE on PostgreSQL).
- Read balances and check funds/ownership/status **after** the lock.
- `lock_timeout = 5s` on every pooled connection: a stuck wait becomes 409 `CONCURRENCY_CONFLICT`
  (retryable) instead of a hung request holding a connection.
- The order is decided by PostgreSQL, not Java: `UUID.compareTo` compares signed longs and disagrees
  with PostgreSQL's UUID ordering.

## Consequences
- Correct under contention, proven by concurrency tests (2 × ₹800: exactly one succeeds;
  60 opposing transfers: no deadlock, exact balances).
- Transactions on the same account serialize. `SYSTEM_CASH` is in every deposit and withdrawal, so it
  is a **hot row**: those operations serialize globally. Acceptable at portfolio scale; at bank scale,
  split it into N sub-accounts or post to it asynchronously in batches.
- `FOR NO KEY UPDATE` (not `FOR UPDATE`) does not block inserts of rows that reference the account
  by foreign key (e.g. new ledger entries in other transactions).

## Alternatives rejected
- Optimistic locking (`@Version`): correct, but under contention it turns into retry storms, and every
  caller needs retry logic. Better when conflicts are rare.
- SERIALIZABLE isolation: also correct, but failures surface as serialization errors that must be
  retried; harder to reason about and to explain.
- Atomic `UPDATE ... SET balance = balance - x WHERE balance >= x`: fine for one account, but a transfer
  needs several rows plus entries with `balance_after`, which needs the locked current value.
