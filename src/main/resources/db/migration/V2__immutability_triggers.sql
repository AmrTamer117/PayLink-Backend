-- ============================================================================
-- V2: Append-Only Immutability Triggers for Financial Ledger & Audit Log
-- Enforces database-level protection against UPDATE and DELETE on
-- ledger_entry (LEDGER_IMMUTABLE) and audit_log (AUDIT_LOG_IMMUTABLE).
-- Targets PostgreSQL 16 PL/pgSQL syntax.
-- ============================================================================

CREATE OR REPLACE FUNCTION prevent_ledger_entry_mutation()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'LEDGER_IMMUTABLE: ledger_entry is strictly append-only; % is not permitted (id=%)',
        TG_OP, OLD.id
        USING ERRCODE = '23001';
END;
$$;

CREATE TRIGGER trg_ledger_entry_immutable
    BEFORE UPDATE OR DELETE ON ledger_entry
    FOR EACH ROW
    EXECUTE FUNCTION prevent_ledger_entry_mutation();

CREATE OR REPLACE FUNCTION prevent_audit_log_mutation()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'AUDIT_LOG_IMMUTABLE: audit_log is strictly append-only; % is not permitted (id=%)',
        TG_OP, OLD.id
        USING ERRCODE = '23001';
END;
$$;

CREATE TRIGGER trg_audit_log_immutable
    BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW
    EXECUTE FUNCTION prevent_audit_log_mutation();
