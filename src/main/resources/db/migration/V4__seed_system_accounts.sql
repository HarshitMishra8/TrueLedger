-- =============================================================================
-- V4: system accounts.
--
-- SYSTEM_CASH is an ASSET (debit-normal) account: the bank's cash. It is the
-- other side of every deposit and withdrawal:
--   Deposit ₹X to A:    DEBIT SYSTEM_CASH X, CREDIT A X   (cash up, bank owes A more)
--   Withdraw ₹X from A: DEBIT A X, CREDIT SYSTEM_CASH X   (bank owes A less, cash down)
--
-- overdraft_allowed = FALSE: cash can never go below zero, because every rupee
-- that leaves was first deposited. A negative SYSTEM_CASH would mean money was
-- created from nothing, so the CHECK constraint is a useful tripwire.
--
-- Known limitation: every deposit/withdrawal locks this one row, so it is a
-- write hot-spot under heavy load (documented in PROGRESS.md).
-- =============================================================================

INSERT INTO accounts (account_number, owner_user_id, type, currency, status, overdraft_allowed, balance)
VALUES ('SYSTEM_CASH', NULL, 'ASSET', 'INR', 'ACTIVE', FALSE, 0);
