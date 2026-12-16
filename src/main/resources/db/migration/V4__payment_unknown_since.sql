-- ============================================================================
-- V4: Track initial UNKNOWN timeout instant on payment for absolute retries
-- ============================================================================

ALTER TABLE payment
    ADD COLUMN unknown_since TIMESTAMPTZ;
