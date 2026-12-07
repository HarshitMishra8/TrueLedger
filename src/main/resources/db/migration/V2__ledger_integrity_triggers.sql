-- =============================================================================
-- V2: database-level guarantees for the ledger.
-- The application enforces the same rules (LedgerEngine, repositories without
-- update/delete). These triggers exist so that a bug, a manual psql session or a
-- future code path cannot break the books. Defence in depth.
-- =============================================================================

-- -----------------------------------------------------------------------------
-- 1. Immutability: ledger and audit rows can never be changed or removed.
--    Mistakes are corrected with a new REVERSAL transaction, never by editing
--    history. That is how accountants (and auditors) expect a ledger to work.
-- -----------------------------------------------------------------------------
CREATE FUNCTION forbid_modification() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION '% on % is not allowed: rows are immutable', TG_OP, TG_TABLE_NAME
        USING ERRCODE = 'restrict_violation',  -- SQLSTATE 23001
              HINT = 'Correct mistakes with a REVERSAL transaction.';
END;
$$;

-- Row-level: blocks UPDATE and DELETE of individual rows.
CREATE TRIGGER trg_ledger_transactions_immutable
    BEFORE UPDATE OR DELETE ON ledger_transactions
    FOR EACH ROW EXECUTE FUNCTION forbid_modification();

CREATE TRIGGER trg_ledger_entries_immutable
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION forbid_modification();

CREATE TRIGGER trg_audit_logs_immutable
    BEFORE UPDATE OR DELETE ON audit_logs
    FOR EACH ROW EXECUTE FUNCTION forbid_modification();

-- Statement-level: TRUNCATE skips row triggers, so it needs its own guard.
CREATE TRIGGER trg_ledger_transactions_no_truncate
    BEFORE TRUNCATE ON ledger_transactions
    FOR EACH STATEMENT EXECUTE FUNCTION forbid_modification();

CREATE TRIGGER trg_ledger_entries_no_truncate
    BEFORE TRUNCATE ON ledger_entries
    FOR EACH STATEMENT EXECUTE FUNCTION forbid_modification();

CREATE TRIGGER trg_audit_logs_no_truncate
    BEFORE TRUNCATE ON audit_logs
    FOR EACH STATEMENT EXECUTE FUNCTION forbid_modification();

-- -----------------------------------------------------------------------------
-- 2. Double-entry balance: for every transaction, at COMMIT time,
--      * it has at least 2 entries, and
--      * sum(DEBIT amounts) = sum(CREDIT amounts).
--
-- Why DEFERRABLE INITIALLY DEFERRED?
--   Entries are inserted one row at a time. After the first INSERT of a ₹500
--   transfer there is a DEBIT of 50000 and no CREDIT yet, so the transaction is
--   temporarily unbalanced. A normal trigger would reject that first row. A
--   deferred constraint trigger waits and runs at COMMIT, when all rows exist.
--
-- Why a trigger on ledger_transactions too?
--   A transaction header with ZERO entries never fires an entries trigger, so it
--   would slip through. The header trigger catches that case.
-- -----------------------------------------------------------------------------
CREATE FUNCTION check_transaction_balanced() RETURNS trigger
    LANGUAGE plpgsql AS
$$
DECLARE
    v_txn_id  UUID;
    v_count   BIGINT;
    v_debits  NUMERIC;  -- sum(bigint) is NUMERIC, so the sum itself cannot overflow
    v_credits NUMERIC;
BEGIN
    IF TG_TABLE_NAME = 'ledger_entries' THEN
        v_txn_id := NEW.transaction_id;
    ELSE
        v_txn_id := NEW.id;
    END IF;

    SELECT count(*),
           coalesce(sum(amount) FILTER (WHERE direction = 'DEBIT'), 0),
           coalesce(sum(amount) FILTER (WHERE direction = 'CREDIT'), 0)
      INTO v_count, v_debits, v_credits
      FROM ledger_entries
     WHERE transaction_id = v_txn_id;

    IF v_count < 2 THEN
        RAISE EXCEPTION 'ledger transaction % has % entries; at least 2 are required',
            v_txn_id, v_count
            USING ERRCODE = 'check_violation';  -- SQLSTATE 23514
    END IF;

    IF v_debits <> v_credits THEN
        RAISE EXCEPTION 'ledger transaction % is unbalanced: debits=% credits=%',
            v_txn_id, v_debits, v_credits
            USING ERRCODE = 'check_violation';
    END IF;

    RETURN NULL;  -- return value of an AFTER trigger is ignored
END;
$$;

CREATE CONSTRAINT TRIGGER trg_ledger_entries_balanced
    AFTER INSERT ON ledger_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_transaction_balanced();

CREATE CONSTRAINT TRIGGER trg_ledger_transactions_balanced
    AFTER INSERT ON ledger_transactions
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_transaction_balanced();
