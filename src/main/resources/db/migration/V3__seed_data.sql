-- ============================================================================
-- V3: Initial PayLink Seed Data (PostgreSQL 16)
-- Seeds:
--   1. Single PLATFORM wallet (user_id IS NULL)
--   2. Demo ADMIN, SUPPORT, and AGENT accounts (BCrypt hashes) + AGENT wallet
--   3. All 11 Section 2.6 system configuration parameters
--   4. Mandatory billers (ELECTROCO, AQUACO, TOPUPNET) + optional NETCO
--      internet service with required input fields and active fee rules
-- ============================================================================

-- ----------------------------------------------------------------------------
-- 1. Single PayLink PLATFORM Wallet
-- ----------------------------------------------------------------------------

INSERT INTO wallet (user_id, wallet_type, currency, version, created_at)
VALUES (NULL, 'PLATFORM', 'EGP', 0, CURRENT_TIMESTAMP);

-- ----------------------------------------------------------------------------
-- 2. Default Demo Accounts (ADMIN, SUPPORT, AGENT) & Linked AGENT Wallet
--    Demo passwords (for local/dev testing only):
--      admin@paylink.eg   -> Admin@PayLink2026!
--      support@paylink.eg -> Support@PayLink2026!
--      agent@paylink.eg   -> Agent@PayLink2026!
-- ----------------------------------------------------------------------------

INSERT INTO app_user (
    role, full_name, phone_number, email, password_hash,
    preferred_language, status, is_manually_blocked, shop_name, terminal_id, created_at
) VALUES
(
    'ADMIN',
    'PayLink System Admin',
    '01000000001',
    'admin@paylink.eg',
    '$2a$10$sHIeP.ArZBwvJvDmFIviBONf7Vz5y2GFvIg4hdBeJCCb3.rIy3HLC',
    'EN',
    'ACTIVE',
    FALSE,
    NULL,
    NULL,
    CURRENT_TIMESTAMP
),
(
    'SUPPORT',
    'PayLink Support Specialist',
    '01000000002',
    'support@paylink.eg',
    '$2a$10$SyB2zfTm77k5QTAKjGq9RuGerzTCkvVVA45MC44RlmlCgfodKJoLi',
    'EN',
    'ACTIVE',
    FALSE,
    NULL,
    NULL,
    CURRENT_TIMESTAMP
),
(
    'AGENT',
    'PayLink Demo Agent',
    '01000000003',
    'agent@paylink.eg',
    '$2a$10$dHZ06VnD2mrdVS2mVqLVs.78vvzbCyVIKK6ZQYwvU6fg8wJMvFrEy',
    'EN',
    'ACTIVE',
    FALSE,
    'PayLink Downtown Kiosk',
    'TERM-EGY-0001',
    CURRENT_TIMESTAMP
);

INSERT INTO wallet (user_id, wallet_type, currency, version, created_at)
VALUES (
    (SELECT id FROM app_user WHERE email = 'agent@paylink.eg'),
    'AGENT',
    'EGP',
    0,
    CURRENT_TIMESTAMP
);

-- ----------------------------------------------------------------------------
-- 3. Section 2.6 System Configuration Parameters (11 Rows)
-- ----------------------------------------------------------------------------

INSERT INTO configuration (updated_by, config_key, value, value_type, description, updated_at)
VALUES
(
    (SELECT id FROM app_user WHERE email = 'admin@paylink.eg'),
    'DAILY_LIMIT_BASIC',
    '5000.00',
    'DECIMAL',
    'Daily cumulative payment limit in EGP for BASIC verification customers',
    CURRENT_TIMESTAMP
),
(
    (SELECT id FROM app_user WHERE email = 'admin@paylink.eg'),
    'DAILY_LIMIT_VERIFIED',
    '30000.00',
    'DECIMAL',
    'Daily cumulative payment limit in EGP for VERIFIED customers',
    CURRENT_TIMESTAMP
),
(
    (SELECT id FROM app_user WHERE email = 'admin@paylink.eg'),
    'SINGLE_PAYMENT_MIN',
    '5.00',
    'DECIMAL',
    'Minimum allowed single bill payment amount in EGP',
    CURRENT_TIMESTAMP
),
(
    (SELECT id FROM app_user WHERE email = 'admin@paylink.eg'),
    'SINGLE_PAYMENT_MAX',
    '10000.00',
    'DECIMAL',
    'Maximum allowed single bill payment amount in EGP',
    CURRENT_TIMESTAMP
),
(
    (SELECT id FROM app_user WHERE email = 'admin@paylink.eg'),
    'TOPUP_MIN_AMOUNT',
    '10.00',
    'DECIMAL',
    'Minimum wallet top-up amount in EGP',
    CURRENT_TIMESTAMP
),
(
    (SELECT id FROM app_user WHERE email = 'admin@paylink.eg'),
    'TOPUP_MAX_AMOUNT',
    '10000.00',
    'DECIMAL',
    'Maximum wallet top-up amount in EGP',
    CURRENT_TIMESTAMP
),
(
    (SELECT id FROM app_user WHERE email = 'admin@paylink.eg'),
    'BILLER_TIMEOUT_SECONDS',
    '10',
    'INTEGER',
    'Maximum seconds to wait for biller response before transitioning payment to UNKNOWN',
    CURRENT_TIMESTAMP
),
(
    (SELECT id FROM app_user WHERE email = 'admin@paylink.eg'),
    'UNKNOWN_RETRY_MINUTES',
    '1,5,15',
    'INT_LIST',
    'Comma-separated retry offset schedule in minutes for UNKNOWN payment status checks',
    CURRENT_TIMESTAMP
),
(
    (SELECT id FROM app_user WHERE email = 'admin@paylink.eg'),
    'NOTIFICATION_MAX_RETRIES',
    '3',
    'INTEGER',
    'Maximum delivery retry attempts for failed SMS and email notifications',
    CURRENT_TIMESTAMP
),
(
    (SELECT id FROM app_user WHERE email = 'admin@paylink.eg'),
    'NOTIFICATION_RETRY_SECONDS',
    '30,120,600',
    'INT_LIST',
    'Comma-separated retry backoff intervals in seconds for failed notifications',
    CURRENT_TIMESTAMP
),
(
    (SELECT id FROM app_user WHERE email = 'admin@paylink.eg'),
    'INQUIRY_TTL_MINUTES',
    '5',
    'INTEGER',
    'Time-to-live in minutes for cached bill inquiry quotes',
    CURRENT_TIMESTAMP
);

-- ----------------------------------------------------------------------------
-- 4. Billers, Services, Required Input Fields, and Active Fee Rules
-- ----------------------------------------------------------------------------

INSERT INTO biller (code, name, category, integration_type, timeout_seconds, status, created_at)
VALUES
    ('ELECTROCO', 'ElectroCo', 'ELECTRICITY', 'SYNC',           10, 'ACTIVE', CURRENT_TIMESTAMP),
    ('AQUACO',    'AquaCo',    'WATER',       'SYNC',           10, 'ACTIVE', CURRENT_TIMESTAMP),
    ('TOPUPNET',  'TopUpNet',  'MOBILE',      'ASYNC_CALLBACK', 10, 'ACTIVE', CURRENT_TIMESTAMP),
    ('NETCO',     'NetCo',     'INTERNET',    'BATCH',          10, 'ACTIVE', CURRENT_TIMESTAMP);

INSERT INTO service (biller_id, name, min_amount, max_amount, status, created_at)
VALUES
(
    (SELECT id FROM biller WHERE code = 'ELECTROCO'),
    'Electricity Bill Payment',
    5.00,
    10000.00,
    'ACTIVE',
    CURRENT_TIMESTAMP
),
(
    (SELECT id FROM biller WHERE code = 'AQUACO'),
    'Water Bill Payment',
    5.00,
    10000.00,
    'ACTIVE',
    CURRENT_TIMESTAMP
),
(
    (SELECT id FROM biller WHERE code = 'TOPUPNET'),
    'Mobile Top-Up',
    5.00,
    10000.00,
    'ACTIVE',
    CURRENT_TIMESTAMP
),
(
    (SELECT id FROM biller WHERE code = 'NETCO'),
    'Internet Bill Payment',
    5.00,
    10000.00,
    'ACTIVE',
    CURRENT_TIMESTAMP
);

INSERT INTO input_field (
    service_id, field_name, display_name, data_type, is_required, validation_rule, display_order
) VALUES
(
    (SELECT s.id FROM service s JOIN biller b ON b.id = s.biller_id WHERE b.code = 'ELECTROCO' AND s.name = 'Electricity Bill Payment'),
    'meterNumber',
    'Meter Number',
    'STRING',
    TRUE,
    '^[0-9]{8,16}$',
    1
),
(
    (SELECT s.id FROM service s JOIN biller b ON b.id = s.biller_id WHERE b.code = 'AQUACO' AND s.name = 'Water Bill Payment'),
    'subscriberNumber',
    'Subscriber Number',
    'STRING',
    TRUE,
    '^[A-Za-z0-9-]{6,20}$',
    1
),
(
    (SELECT s.id FROM service s JOIN biller b ON b.id = s.biller_id WHERE b.code = 'TOPUPNET' AND s.name = 'Mobile Top-Up'),
    'mobileNumber',
    'Mobile Number',
    'STRING',
    TRUE,
    '^01[0125][0-9]{8}$',
    1
),
(
    (SELECT s.id FROM service s JOIN biller b ON b.id = s.biller_id WHERE b.code = 'NETCO' AND s.name = 'Internet Bill Payment'),
    'accountNumber',
    'Account Number',
    'STRING',
    TRUE,
    '^[A-Za-z0-9-]{6,20}$',
    1
);

INSERT INTO fee_rule (
    service_id, fee_type, fixed_amount, percentage_rate, min_fee,
    tier_threshold, fee_above_threshold, effective_from, effective_to, status
) VALUES
(
    (SELECT s.id FROM service s JOIN biller b ON b.id = s.biller_id WHERE b.code = 'ELECTROCO' AND s.name = 'Electricity Bill Payment'),
    'FIXED',
    2.50,
    NULL,
    NULL,
    NULL,
    NULL,
    '2026-01-01T00:00:00Z',
    NULL,
    'ACTIVE'
),
(
    (SELECT s.id FROM service s JOIN biller b ON b.id = s.biller_id WHERE b.code = 'AQUACO' AND s.name = 'Water Bill Payment'),
    'FIXED',
    2.50,
    NULL,
    NULL,
    NULL,
    NULL,
    '2026-01-01T00:00:00Z',
    NULL,
    'ACTIVE'
),
(
    (SELECT s.id FROM service s JOIN biller b ON b.id = s.biller_id WHERE b.code = 'TOPUPNET' AND s.name = 'Mobile Top-Up'),
    'PERCENTAGE',
    NULL,
    0.0150,
    1.00,
    NULL,
    NULL,
    '2026-01-01T00:00:00Z',
    NULL,
    'ACTIVE'
),
(
    (SELECT s.id FROM service s JOIN biller b ON b.id = s.biller_id WHERE b.code = 'NETCO' AND s.name = 'Internet Bill Payment'),
    'TIERED',
    2.00,
    NULL,
    NULL,
    200.00,
    4.00,
    '2026-01-01T00:00:00Z',
    NULL,
    'ACTIVE'
);
