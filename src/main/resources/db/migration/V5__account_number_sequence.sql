-- =============================================================================
-- V5: sequence for customer account numbers.
--
-- Account number format (built in Java, see AccountNumber):
--   "TL" + 10-digit zero-padded sequence value + 1 Luhn check digit
--   e.g. sequence value 1 -> TL00000000018
--
-- Why a sequence and not "SELECT max(...) + 1":
--   nextval() is atomic and never blocks on other transactions, so two concurrent
--   "open account" requests always get different numbers. max()+1 would let both
--   read the same max and collide on uq_accounts_account_number.
--
-- Gaps are expected: a value taken by a transaction that rolls back is not reused.
-- That is fine for account numbers (they only need to be unique, not gapless).
--
-- MAXVALUE keeps the value within the 10 digits reserved for it in the format.
-- =============================================================================

CREATE SEQUENCE account_number_seq
    AS BIGINT
    START WITH 1
    INCREMENT BY 1
    MINVALUE 1
    MAXVALUE 9999999999
    NO CYCLE;   -- never wrap around and hand out an already-used number

-- USAGE allows nextval()/currval() and nothing else (no setval, no ALTER).
-- Without this grant the app role gets "permission denied for sequence".
GRANT USAGE ON SEQUENCE account_number_seq TO trueledger_app;
