-- V8: Extend append-only immutability triggers to block TRUNCATE on ledger tables

CREATE TRIGGER trg_prevent_ledger_transactions_truncate
    BEFORE TRUNCATE ON ledger_transactions
    FOR EACH STATEMENT
    EXECUTE FUNCTION prevent_ledger_mutation();

CREATE TRIGGER trg_prevent_ledger_entries_truncate
    BEFORE TRUNCATE ON ledger_entries
    FOR EACH STATEMENT
    EXECUTE FUNCTION prevent_ledger_mutation();
