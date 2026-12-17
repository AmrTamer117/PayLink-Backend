'use strict';

/**
 * PayLink Mock Biller Server — ElectroCo (API v2, REST/JSON + HMAC-SHA256 + Piasters)
 *
 * Contract:
 *   GET  /api/v2/bills/{meter_ref}  - Look up mock electricity bill (amount_piasters integer)
 *   POST /api/v2/payments           - Confirm payment immediately; idempotent by tx_ref
 *   GET  /api/v2/payments/{tx_ref}  - Query previously recorded payment status
 *   GET  /settlement/{date}         - Download daily CSV settlement file (YYYY-MM-DD, Africa/Cairo)
 *   GET  /health                    - Liveness check (always 200 {"status":"UP"}, never faulted)
 *   POST /admin/config              - Fault injection for /api/v2/* (delayMs, outage), never faulted
 *
 * Authentication (all /api/v2/* endpoints):
 *   X-ElectroCo-Timestamp: <unix epoch seconds>
 *   X-ElectroCo-Signature: <hex HMAC-SHA256 of "<timestamp>.<METHOD>.<pathname>.<rawBody>">
 *   Missing, expired (>300s skew), or invalid signatures are rejected with HTTP 401.
 *
 * Money rule:
 *   All amounts are exchanged as exact integer piasters (1 EGP = 100 piasters)
 *   using BigInt internally with zero floating-point arithmetic.
 */

const crypto = require('node:crypto');
const http = require('node:http');

const PORT = Number.parseInt(process.env.PORT || '8081', 10);
const CURRENCY = 'EGP';
const DEV_ONLY_DEFAULT_SECRET = 'dev-only-electroco-local-secret';
const HAS_CUSTOM_SECRET = Boolean(process.env.ELECTROCO_SHARED_SECRET);
const SHARED_SECRET = process.env.ELECTROCO_SHARED_SECRET || DEV_ONLY_DEFAULT_SECRET;
const MAX_CLOCK_SKEW_SECONDS = 300;

const CAIRO_DATE_FORMATTER = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Africa/Cairo',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
});

// ============================================================================
// MOCK DATA — Seed electricity bills for local and integration testing only.
// Optional override via MOCK_BILLS_JSON environment variable (JSON array).
// ============================================================================
const DEFAULT_MOCK_BILLS = [
    {
        meterNumber: '10000001',
        customerName: 'Ahmed Hassan (Mock)',
        amountDue: '350.00',
        billingMonth: '2026-12',
    },
    {
        meterNumber: '10000002',
        customerName: 'Mona Ali (Mock)',
        amountDue: '125.50',
        billingMonth: '2026-12',
    },
    {
        meterNumber: '10000003',
        customerName: 'Tarek Mahmoud (Mock)',
        amountDue: '780.75',
        billingMonth: '2026-12',
    },
    {
        meterNumber: '10000004',
        customerName: 'Salma Youssef (Mock)',
        amountDue: '42.25',
        billingMonth: '2026-12',
    },
    {
        meterNumber: '10000005',
        customerName: 'Karim Nabil (Mock)',
        amountDue: '200.00',
        billingMonth: '2026-12',
    },
];

const DECIMAL_AMOUNT_REGEX = /^\d+(?:\.\d{1,2})?$/;
const ISO_DATE_REGEX = /^(\d{4})-(\d{2})-(\d{2})$/;
const MAX_BODY_BYTES = 1024 * 1024;

function parseDecimalToPiasters(rawAmount) {
    if (typeof rawAmount !== 'string') {
        return null;
    }
    const trimmed = rawAmount.trim();
    if (!DECIMAL_AMOUNT_REGEX.test(trimmed)) {
        return null;
    }
    const [wholePart, fracPart = ''] = trimmed.split('.');
    const normalizedFrac = fracPart.padEnd(2, '0');
    return BigInt(wholePart) * 100n + BigInt(normalizedFrac);
}

function parseIntegerPiasters(rawValue) {
    if (typeof rawValue !== 'number' || !Number.isSafeInteger(rawValue) || rawValue <= 0) {
        return null;
    }
    return BigInt(rawValue);
}

function formatPiastersToDecimal(piasters) {
    const whole = piasters / 100n;
    const frac = (piasters % 100n).toString().padStart(2, '0');
    return `${whole.toString()}.${frac}`;
}

function loadSeedBills() {
    const source = process.env.MOCK_BILLS_JSON
        ? JSON.parse(process.env.MOCK_BILLS_JSON)
        : DEFAULT_MOCK_BILLS;

    if (!Array.isArray(source)) {
        throw new Error('MOCK_BILLS_JSON must be a JSON array of bill objects');
    }

    const billMap = new Map();
    for (const item of source) {
        const piasters = parseDecimalToPiasters(item.amountDue);
        if (!item.meterNumber || piasters === null || piasters <= 0n) {
            throw new Error(`Invalid mock bill entry for meter: ${item.meterNumber}`);
        }
        billMap.set(String(item.meterNumber), {
            meterRef: String(item.meterNumber),
            customerName: String(item.customerName || 'Mock Customer'),
            amountPiasters: piasters,
            currency: CURRENCY,
            billingMonth: String(item.billingMonth || '2026-12'),
        });
    }
    return billMap;
}

function isValidCalendarDate(dateStr) {
    const match = ISO_DATE_REGEX.exec(dateStr);
    if (!match) {
        return false;
    }
    const year = Number.parseInt(match[1], 10);
    const month = Number.parseInt(match[2], 10);
    const day = Number.parseInt(match[3], 10);
    const candidate = new Date(Date.UTC(year, month - 1, day));
    return (
        candidate.getUTCFullYear() === year &&
        candidate.getUTCMonth() === month - 1 &&
        candidate.getUTCDate() === day
    );
}

function formatCairoBusinessDate(date) {
    return CAIRO_DATE_FORMATTER.format(date);
}

function csvEscape(value) {
    const str = String(value ?? '');
    if (/[",\r\n]/.test(str)) {
        return `"${str.replace(/"/g, '""')}"`;
    }
    return str;
}

function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
}

function sendJson(res, statusCode, payload) {
    const body = JSON.stringify(payload);
    res.writeHead(statusCode, {
        'Content-Type': 'application/json; charset=utf-8',
        'Content-Length': Buffer.byteLength(body),
    });
    res.end(body);
}

function sendCsv(res, statusCode, filename, content) {
    res.writeHead(statusCode, {
        'Content-Type': 'text/csv; charset=utf-8',
        'Content-Disposition': `attachment; filename="${filename}"`,
        'Content-Length': Buffer.byteLength(content),
    });
    res.end(content);
}

function readRawBody(req) {
    return new Promise((resolve, reject) => {
        const chunks = [];
        let totalBytes = 0;

        req.on('data', (chunk) => {
            totalBytes += chunk.length;
            if (totalBytes > MAX_BODY_BYTES) {
                reject(Object.assign(new Error('Request body too large'), { statusCode: 413 }));
                req.destroy();
                return;
            }
            chunks.push(chunk);
        });

        req.on('end', () => {
            resolve(Buffer.concat(chunks).toString('utf8'));
        });

        req.on('error', (err) => {
            reject(Object.assign(err, { statusCode: 400 }));
        });
    });
}

function parseJsonObject(rawBody, required) {
    const trimmed = (rawBody || '').trim();
    if (!trimmed) {
        if (required) {
            throw Object.assign(new Error('Request body is required'), { statusCode: 400 });
        }
        return {};
    }
    try {
        const parsed = JSON.parse(trimmed);
        if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
            throw Object.assign(new Error('Request body must be a JSON object'), { statusCode: 400 });
        }
        return parsed;
    } catch (err) {
        if (err.statusCode) {
            throw err;
        }
        throw Object.assign(new Error('Invalid JSON request body'), { statusCode: 400 });
    }
}

function verifyRequestSignature(req, res, method, pathname, rawBody) {
    const signature = req.headers['x-electroco-signature'];
    const timestamp = req.headers['x-electroco-timestamp'];

    if (typeof signature !== 'string' || !signature.trim()
        || typeof timestamp !== 'string' || !timestamp.trim()) {
        sendJson(res, 401, {
            error: 'UNAUTHORIZED',
            message: 'Missing X-ElectroCo-Signature or X-ElectroCo-Timestamp header',
        });
        return false;
    }

    const tsSeconds = Number.parseInt(timestamp.trim(), 10);
    const nowSeconds = Math.floor(Date.now() / 1000);
    if (!/^\d+$/.test(timestamp.trim()) || !Number.isSafeInteger(tsSeconds)
        || Math.abs(nowSeconds - tsSeconds) > MAX_CLOCK_SKEW_SECONDS) {
        sendJson(res, 401, {
            error: 'UNAUTHORIZED',
            message: 'Invalid or expired X-ElectroCo-Timestamp header',
        });
        return false;
    }

    const canonical = `${timestamp.trim()}.${method.toUpperCase()}.${pathname}.${rawBody || ''}`;
    const expected = crypto
        .createHmac('sha256', SHARED_SECRET)
        .update(canonical, 'utf8')
        .digest('hex');

    const sigBuf = Buffer.from(signature.trim().toLowerCase(), 'utf8');
    const expBuf = Buffer.from(expected, 'utf8');
    if (sigBuf.length !== expBuf.length || !crypto.timingSafeEqual(sigBuf, expBuf)) {
        sendJson(res, 401, {
            error: 'UNAUTHORIZED',
            message: 'Invalid X-ElectroCo-Signature',
        });
        return false;
    }

    return true;
}

const bills = loadSeedBills();
const paymentsByRef = new Map();
let paymentSequence = 0;

const faultConfig = {
    delayMs: 0,
    outage: false,
};

function toPublicPaymentV2(record) {
    return {
        tx_ref: record.txRef,
        biller_tx_ref: record.billerTxRef,
        meter_ref: record.meterRef,
        amount_piasters: Number(record.amountPiasters),
        currency: record.currency,
        status: record.status,
        paid_at: record.paidAt,
        business_date: record.businessDate,
    };
}

async function applyFaultInjection(res) {
    if (faultConfig.delayMs > 0) {
        await sleep(faultConfig.delayMs);
    }
    if (faultConfig.outage) {
        sendJson(res, 503, {
            error: 'SERVICE_UNAVAILABLE',
            message: 'ElectroCo is temporarily unavailable due to simulated outage',
        });
        return true;
    }
    return false;
}

async function handleAdminConfig(req, res) {
    let body;
    try {
        const raw = await readRawBody(req);
        body = parseJsonObject(raw, true);
    } catch (err) {
        sendJson(res, err.statusCode || 400, { error: 'INVALID_REQUEST', message: err.message });
        return;
    }

    if (body.delayMs !== undefined) {
        if (!Number.isInteger(body.delayMs) || body.delayMs < 0) {
            sendJson(res, 400, {
                error: 'INVALID_REQUEST',
                message: 'delayMs must be a non-negative integer',
            });
            return;
        }
    }

    if (body.outage !== undefined && typeof body.outage !== 'boolean') {
        sendJson(res, 400, {
            error: 'INVALID_REQUEST',
            message: 'outage must be a boolean',
        });
        return;
    }

    if (body.delayMs !== undefined) {
        faultConfig.delayMs = body.delayMs;
    }
    if (body.outage !== undefined) {
        faultConfig.outage = body.outage;
    }

    sendJson(res, 200, {
        delayMs: faultConfig.delayMs,
        outage: faultConfig.outage,
    });
}

function handleGetBillV2(res, meterRef) {
    const bill = bills.get(meterRef);
    if (!bill) {
        sendJson(res, 404, {
            error: 'BILL_NOT_FOUND',
            message: `No bill found for meter_ref ${meterRef}`,
        });
        return;
    }

    sendJson(res, 200, {
        meter_ref: bill.meterRef,
        customer_name: bill.customerName,
        amount_piasters: Number(bill.amountPiasters),
        currency: bill.currency,
        billing_month: bill.billingMonth,
        status: 'UNPAID',
    });
}

function handlePostPaymentV2(res, rawBody) {
    let body;
    try {
        body = parseJsonObject(rawBody, true);
    } catch (err) {
        sendJson(res, err.statusCode || 400, { error: 'INVALID_REQUEST', message: err.message });
        return;
    }

    const txRef = typeof body.tx_ref === 'string' ? body.tx_ref.trim() : '';
    const meterRef = typeof body.meter_ref === 'string' ? body.meter_ref.trim() : '';
    const amountPiasters = parseIntegerPiasters(body.amount_piasters);

    if (!txRef) {
        sendJson(res, 400, {
            error: 'INVALID_REQUEST',
            message: 'tx_ref is required and must be a non-empty string',
        });
        return;
    }

    if (!meterRef) {
        sendJson(res, 400, {
            error: 'INVALID_REQUEST',
            message: 'meter_ref is required and must be a non-empty string',
        });
        return;
    }

    if (amountPiasters === null) {
        sendJson(res, 400, {
            error: 'INVALID_REQUEST',
            message: 'amount_piasters must be a positive integer (1 EGP = 100 piasters)',
        });
        return;
    }

    if (paymentsByRef.has(txRef)) {
        sendJson(res, 200, toPublicPaymentV2(paymentsByRef.get(txRef)));
        return;
    }

    if (!bills.has(meterRef)) {
        sendJson(res, 404, {
            error: 'METER_NOT_FOUND',
            message: `Unknown meter_ref ${meterRef}`,
        });
        return;
    }

    paymentSequence += 1;
    const now = new Date();
    const record = {
        txRef,
        billerTxRef: `ELC-V2-${String(paymentSequence).padStart(6, '0')}`,
        meterRef,
        amountPiasters,
        currency: CURRENCY,
        status: 'SUCCESS',
        paidAt: now.toISOString(),
        businessDate: formatCairoBusinessDate(now),
    };

    paymentsByRef.set(txRef, record);
    sendJson(res, 200, toPublicPaymentV2(record));
}

function handleGetPaymentV2(res, txRef) {
    const record = paymentsByRef.get(txRef);
    if (!record) {
        sendJson(res, 404, {
            error: 'PAYMENT_NOT_FOUND',
            message: `No payment found for tx_ref ${txRef}`,
        });
        return;
    }

    sendJson(res, 200, toPublicPaymentV2(record));
}

function handleSettlement(res, dateStr) {
    if (!isValidCalendarDate(dateStr)) {
        sendJson(res, 400, {
            error: 'INVALID_DATE',
            message: 'date must be a valid calendar date in YYYY-MM-DD format',
        });
        return;
    }

    const lines = ['tx_ref,biller_tx_ref,meter_ref,amount_piasters,currency,status,paid_at'];
    for (const record of paymentsByRef.values()) {
        if (record.businessDate === dateStr) {
            lines.push(
                [
                    record.txRef,
                    record.billerTxRef,
                    record.meterRef,
                    record.amountPiasters.toString(),
                    record.currency,
                    record.status,
                    record.paidAt,
                ]
                    .map(csvEscape)
                    .join(',')
            );
        }
    }

    sendCsv(res, 200, `electroco-settlement-${dateStr}.csv`, `${lines.join('\n')}\n`);
}

const server = http.createServer(async (req, res) => {
    try {
        const parsedUrl = new URL(req.url, `http://${req.headers.host || 'localhost'}`);
        const pathname = parsedUrl.pathname;
        const method = req.method;

        // Health and fault-injection endpoints are never delayed, blocked, or signed.
        if (method === 'GET' && pathname === '/health') {
            sendJson(res, 200, { status: 'UP' });
            return;
        }

        if (method === 'POST' && pathname === '/admin/config') {
            await handleAdminConfig(req, res);
            return;
        }

        const settlementMatch = /^\/settlement\/([^/]+)$/.exec(pathname);
        if (method === 'GET' && settlementMatch) {
            handleSettlement(res, decodeURIComponent(settlementMatch[1]));
            return;
        }

        if (pathname.startsWith('/api/v2/')) {
            const blocked = await applyFaultInjection(res);
            if (blocked) {
                return;
            }

            const rawBody = await readRawBody(req);
            if (!verifyRequestSignature(req, res, method, pathname, rawBody)) {
                return;
            }

            const billMatch = /^\/api\/v2\/bills\/([^/]+)$/.exec(pathname);
            if (method === 'GET' && billMatch) {
                handleGetBillV2(res, decodeURIComponent(billMatch[1]));
                return;
            }

            if (method === 'POST' && pathname === '/api/v2/payments') {
                handlePostPaymentV2(res, rawBody);
                return;
            }

            const paymentMatch = /^\/api\/v2\/payments\/([^/]+)$/.exec(pathname);
            if (method === 'GET' && paymentMatch) {
                handleGetPaymentV2(res, decodeURIComponent(paymentMatch[1]));
                return;
            }
        }

        sendJson(res, 404, { error: 'NOT_FOUND', message: `Route not found: ${method} ${pathname}` });
    } catch (err) {
        console.error('[mock-electroco] Unhandled request error:', err);
        if (!res.headersSent) {
            sendJson(res, 500, { error: 'INTERNAL_ERROR', message: 'Unexpected mock server error' });
        }
    }
});

server.listen(PORT, () => {
    console.log(
        `[mock-electroco] API v2 listening on port ${PORT} with ${bills.size} seed bills (secretSource=${HAS_CUSTOM_SECRET ? 'env' : 'dev-default'})`
    );
});

function shutdown(signal) {
    console.log(`[mock-electroco] received ${signal}, shutting down`);
    server.close(() => process.exit(0));
}

process.on('SIGTERM', () => shutdown('SIGTERM'));
process.on('SIGINT', () => shutdown('SIGINT'));