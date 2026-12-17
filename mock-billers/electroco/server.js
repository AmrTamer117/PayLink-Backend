'use strict';

/**
 * PayLink Mock Biller Server — ElectroCo (API v1, REST/JSON)
 *
 * Contract:
 *   GET  /api/v1/bills/{meter}   - Look up mock electricity bill (decimal string amount, EGP)
 *   POST /api/v1/payments        - Confirm payment immediately; idempotent by PayLink reference
 *   GET  /api/v1/payments/{ref}  - Query previously recorded payment status
 *   GET  /settlement/{date}      - Download daily CSV settlement file (YYYY-MM-DD, Africa/Cairo)
 *   GET  /health                 - Liveness check (always 200 {"status":"UP"}, never faulted)
 *   POST /admin/config           - Fault injection for /api/v1/* (delayMs, outage), never faulted
 *
 * Money rule:
 *   All amounts are exchanged as exact decimal strings (e.g., "350.00") and parsed into
 *   integer piasters (BigInt) with zero floating-point arithmetic.
 */

const http = require('node:http');

const PORT = Number.parseInt(process.env.PORT || '8081', 10);
const CURRENCY = 'EGP';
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
      meterNumber: String(item.meterNumber),
      customerName: String(item.customerName || 'Mock Customer'),
      amountDuePiasters: piasters,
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

function readJsonBody(req) {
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
      const raw = Buffer.concat(chunks).toString('utf8').trim();
      if (!raw) {
        reject(Object.assign(new Error('Request body is required'), { statusCode: 400 }));
        return;
      }
      try {
        const parsed = JSON.parse(raw);
        if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
          reject(Object.assign(new Error('Request body must be a JSON object'), { statusCode: 400 }));
          return;
        }
        resolve(parsed);
      } catch {
        reject(Object.assign(new Error('Invalid JSON request body'), { statusCode: 400 }));
      }
    });

    req.on('error', (err) => {
      reject(Object.assign(err, { statusCode: 400 }));
    });
  });
}

const bills = loadSeedBills();
const paymentsByRef = new Map();
let paymentSequence = 0;

const faultConfig = {
  delayMs: 0,
  outage: false,
};

function toPublicPayment(record) {
  return {
    reference: record.reference,
    billerReference: record.billerReference,
    meterNumber: record.meterNumber,
    amount: formatPiastersToDecimal(record.amountPiasters),
    currency: record.currency,
    status: record.status,
    paidAt: record.paidAt,
    businessDate: record.businessDate,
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
    body = await readJsonBody(req);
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

function handleGetBill(res, meterNumber) {
  const bill = bills.get(meterNumber);
  if (!bill) {
    sendJson(res, 404, {
      error: 'BILL_NOT_FOUND',
      message: `No bill found for meter number ${meterNumber}`,
    });
    return;
  }

  sendJson(res, 200, {
    meterNumber: bill.meterNumber,
    customerName: bill.customerName,
    amountDue: formatPiastersToDecimal(bill.amountDuePiasters),
    currency: bill.currency,
    billingMonth: bill.billingMonth,
    status: 'UNPAID',
  });
}

async function handlePostPayment(req, res) {
  let body;
  try {
    body = await readJsonBody(req);
  } catch (err) {
    sendJson(res, err.statusCode || 400, { error: 'INVALID_REQUEST', message: err.message });
    return;
  }

  const reference = typeof body.reference === 'string' ? body.reference.trim() : '';
  const meterNumber = typeof body.meterNumber === 'string' ? body.meterNumber.trim() : '';
  const amountPiasters = parseDecimalToPiasters(body.amount);

  if (!reference) {
    sendJson(res, 400, {
      error: 'INVALID_REQUEST',
      message: 'reference is required and must be a non-empty string',
    });
    return;
  }

  if (!meterNumber) {
    sendJson(res, 400, {
      error: 'INVALID_REQUEST',
      message: 'meterNumber is required and must be a non-empty string',
    });
    return;
  }

  if (amountPiasters === null || amountPiasters <= 0n) {
    sendJson(res, 400, {
      error: 'INVALID_REQUEST',
      message: 'amount must be a positive decimal string with up to 2 decimal places (e.g. "350.00")',
    });
    return;
  }

  if (paymentsByRef.has(reference)) {
    sendJson(res, 200, toPublicPayment(paymentsByRef.get(reference)));
    return;
  }

  if (!bills.has(meterNumber)) {
    sendJson(res, 404, {
      error: 'METER_NOT_FOUND',
      message: `Unknown meter number ${meterNumber}`,
    });
    return;
  }

  paymentSequence += 1;
  const now = new Date();
  const record = {
    reference,
    billerReference: `ELC-${String(paymentSequence).padStart(6, '0')}`,
    meterNumber,
    amountPiasters,
    currency: CURRENCY,
    status: 'SUCCESS',
    paidAt: now.toISOString(),
    businessDate: formatCairoBusinessDate(now),
  };

  paymentsByRef.set(reference, record);
  sendJson(res, 200, toPublicPayment(record));
}

function handleGetPayment(res, reference) {
  const record = paymentsByRef.get(reference);
  if (!record) {
    sendJson(res, 404, {
      error: 'PAYMENT_NOT_FOUND',
      message: `No payment found for reference ${reference}`,
    });
    return;
  }

  sendJson(res, 200, toPublicPayment(record));
}

function handleSettlement(res, dateStr) {
  if (!isValidCalendarDate(dateStr)) {
    sendJson(res, 400, {
      error: 'INVALID_DATE',
      message: 'date must be a valid calendar date in YYYY-MM-DD format',
    });
    return;
  }

  const lines = ['reference,biller_reference,meter_number,amount,currency,status,paid_at'];
  for (const record of paymentsByRef.values()) {
    if (record.businessDate === dateStr) {
      lines.push(
        [
          record.reference,
          record.billerReference,
          record.meterNumber,
          formatPiastersToDecimal(record.amountPiasters),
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

    // Health and fault-injection endpoints are never delayed or blocked.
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

    if (pathname.startsWith('/api/v1/')) {
      const blocked = await applyFaultInjection(res);
      if (blocked) {
        return;
      }

      const billMatch = /^\/api\/v1\/bills\/([^/]+)$/.exec(pathname);
      if (method === 'GET' && billMatch) {
        handleGetBill(res, decodeURIComponent(billMatch[1]));
        return;
      }

      if (method === 'POST' && pathname === '/api/v1/payments') {
        await handlePostPayment(req, res);
        return;
      }

      const paymentMatch = /^\/api\/v1\/payments\/([^/]+)$/.exec(pathname);
      if (method === 'GET' && paymentMatch) {
        handleGetPayment(res, decodeURIComponent(paymentMatch[1]));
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
  console.log(`[mock-electroco] listening on port ${PORT} with ${bills.size} seed bills`);
});

function shutdown(signal) {
  console.log(`[mock-electroco] received ${signal}, shutting down`);
  server.close(() => process.exit(0));
}

process.on('SIGTERM', () => shutdown('SIGTERM'));
process.on('SIGINT', () => shutdown('SIGINT'));
