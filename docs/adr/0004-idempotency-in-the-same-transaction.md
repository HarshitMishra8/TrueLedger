# 0004. Idempotency record in the same DB transaction as the posting

**Status:** Accepted

## Context
A client sends "transfer ₹300", the network drops the response, the client retries. Without
protection, ₹600 moves. Storing the key in a separate step (or in a cache) leaves a gap: crash after
posting but before saving the key → the retry posts again.

## Decision
- `Idempotency-Key` header required on every money-moving POST, scoped per user:
  `UNIQUE (user_id, idempotency_key)`.
- One DB transaction: INSERT the record (claims the key) → lock accounts → post → store the response
  (status + JSON body) → COMMIT. All or nothing.
- A concurrent duplicate blocks on the unique index until the first commits, gets a unique violation,
  and in a **new, read-only** transaction loads and replays the stored response
  (`Idempotent-Replayed: true`).
- Same key with a different body (SHA-256 of the canonical request + endpoint) → 422
  `IDEMPOTENCY_KEY_REUSED`.
- Records expire after 24 h (hourly cleanup job).

## Consequences
- Exactly-once effect per key, proven with 20 concurrent identical requests → exactly one posting.
- **Failed requests store nothing** (they roll back), so a retry after a failure is a fresh attempt.
  This is safe (a failure moved no money) and simple, but differs from Stripe, which stores and
  replays failures too. Visible effect: "insufficient funds", then a deposit, then the same key → succeeds.
- The service refuses to run inside a caller's transaction: PostgreSQL aborts a whole transaction on
  the first error, so the replay must run in a new one.
- After 24 h the same key is a new operation (documented contract).

## Alternatives rejected
- Redis/in-memory key store: a second system that can disagree with the database (and Redis is out of
  scope by project rule).
- Check-then-insert (`SELECT` first): two concurrent requests both see "no record".
