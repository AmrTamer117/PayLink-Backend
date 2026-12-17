'use strict';

/**
 * PayLink Mock Biller Server — TopUpNet (Async REST/JSON + HMAC-SHA256 Callbacks, port 8083)
 *
 * Contract:
 *   POST /api/v1/topups                     - Accepts { reference, mobileNumber, amount }.
 *                                             Validates inputs (400 on invalid), immediately returns
 *                                             HTTP 202 {"status":"accepted","reference":"..."}
 *                                             (never returns final success/failed synchronously),
 *                                             then asynchronously POSTs an HMAC-SHA256 signed callback.
 *   POST /admin/config                      - Runtime control (never delayed):
 *                                             { "outcome": "success"|"failed",
 *                                               "callbackDelayMs": <int >= 0>,
 *                                               "duplicateCount": <int >= 0> }
 *   POST /admin/callbacks/{reference}/resend - Re-sends the exact stored callback body & signature
 *                                              once more for {reference} (404 if unknown).
 *   GET  /settlement/{date}                 - Daily JSON settlement file (YYYY-MM-DD, Africa/Cairo).
 *                                             Returns 400 on invalid date.
 *   GET  /health                            - Liveness check: 200 {"status":"UP"} (never delayed).
 *
 * Callback Contract:
 *   Target:  PAYLINK_CALLBACK_URL (default: http://paylink-app:8080/api/v1/callbacks/topupnet)
 *   Method:  POST
 *   Headers: Content-Type: application/json; charset=utf-8
 *            X-TopUpNet-Signature: <hex HMAC-SHA256 of exact raw UTF-8 request body>
 *   Body:    { eventId, reference, billerReference, mobileNumber, amount, currency, status, timestamp }
 *
 * Environment Variables:
 *   PORT                           - Listening port (default: 8083)
 *   PAYLINK_CALLBACK_URL           - Destination webhook URL on PayLink
 *   TOPUPNET_SHARED_SECRET         - HMAC-SHA256 signing key (dev-only local fallback used ONLY when
 *                                    unset: "dev-only-topupnet-local-secret"; never logged)
 *   TOPUPNET_OUTCOME               - Default callback outcome: "success" | "failed" (default: "success")
 *   TOPUPNET_CALLBACK_DELAY_MS     - Default async delay in ms before callback (default: 500)
 *   TOPUPNET_DUPLICATE_COUNT       - Default extra identical callback deliveries (default: 0)
 *   TOPUPNET_DUPLICATE_INTERVAL_MS - Spacing in ms between extra duplicate deliveries (default: 150)
 *
 * Money Rule:
 *   All amounts are decimal strings (e.g. "50.00") validated and stored via BigInt integer piasters.
 *   Zero floating-point parsing or arithmetic is used for money.
 */

const crypto = require('node:crypto');
const http = require('node:http');
const https = require('node:https');

const CURRENCY = 'EGP';
const MAX_BODY_BYTES = 1024 * 1024;
const CALLBACK_TIMEOUT_MS = 10000;
const DECIMAL_AMOUNT_REGEX = /^\d+(?:\.\d{1,2})?$/;
const EGYPTIAN_MOBILE_REGEX = /^01[0125][0-9]{8}$/;
const ISO_DATE_REGEX = /^(\d{4})-(\d{2})-(\d{2})$/;

// Dev-only fallback for local runs when TOPUPNET_SHARED_SECRET is not provided.
const DEV_ONLY_DEFAULT_SECRET = 'dev-only-topupnet-local-secret';

const PORT = parseNonNegativeInt(process.env.PORT, 8083);
const CALLBACK_URL = process.env.PAYLINK_CALLBACK_URL || 'http://paylink-app:8080/api/v1/callbacks/topupnet';
const HAS_CUSTOM_SECRET = Boolean(process.env.TOPUPNET_SHARED_SECRET);
const SHARED_SECRET = process.env.TOPUPNET_SHARED_SECRET || DEV_ONLY_DEFAULT_SECRET;
const DUPLICATE_INTERVAL_MS = parseNonNegativeInt(process.env.TOPUPNET_DUPLICATE_INTERVAL_MS, 150);

const CAIRO_DATE_FORMATTER = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Africa/Cairo',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
});

const adminConfig = {
  outcome: parseOutcome(process.env.TOPUPNET_OUTCOME) || 'success',
  callbackDelayMs: parseNonNegativeInt(process.env.TOPUPNET_CALLBACK_DELAY_MS, 500),
  duplicateCount: parseNonNegativeInt(process.env.TOPUPNET_DUPLICATE_COUNT, 0),
};

const topupsByRef = new Map();
let sequence = 0;

function parseNonNegativeInt(raw, fallback) {
  if (raw === undefined || raw === '') {
    return fallback;
  }
  const parsed = Number.parseInt(raw, 10);
  if (!Number.isInteger(parsed) || parsed < 0) {
    return fallback;
  }
  return parsed;
}

function parseOutcome(raw) {
  if (typeof raw !== 'string') {
    return null;
  }
  const normalized = raw.trim().toLowerCase();
  if (normalized === 'success' || normalized === 'failed') {
    return normalized;
  }
  return null;
}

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

function signRawBody(rawBodyBuffer) {
  return crypto.createHmac('sha256', SHARED_SECRET).update(rawBodyBuffer).digest('hex');
}

function sendJson(res, statusCode, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
  });
  res.end(body);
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

function postSignedCallback(record) {
  return new Promise((resolve) => {
    let target;
    try {
      target = new URL(CALLBACK_URL);
    } catch (err) {
      console.error(`[mock-topupnet] Invalid PAYLINK_CALLBACK_URL (${CALLBACK_URL}): ${err.message}`);
      resolve({ delivered: false, httpStatus: null, error: err.message });
      return;
    }

    const transport = target.protocol === 'https:' ? https : http;
    const rawBuffer = record.callbackRawBuffer;

    const req = transport.request(
      target,
      {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json; charset=utf-8',
          'Content-Length': rawBuffer.length,
          'X-TopUpNet-Signature': record.callbackSignature,
        },
        timeout: CALLBACK_TIMEOUT_MS,
      },
      (resp) => {
        // Drain response body to free the socket.
        resp.resume();
        resp.on('end', () => {
          const ok = resp.statusCode >= 200 && resp.statusCode < 300;
          if (!ok) {
            console.warn(
              `[mock-topupnet] Callback for ref=${record.reference} returned HTTP ${resp.statusCode}`
            );
          }
          resolve({ delivered: ok, httpStatus: resp.statusCode, error: null });
        });
      }
    );

    req.on('timeout', () => {
      req.destroy(new Error(`Callback timed out after ${CALLBACK_TIMEOUT_MS}ms`));
    });

    req.on('error', (err) => {
      console.error(`[mock-topupnet] Callback delivery failed for ref=${record.reference}: ${err.message}`);
      resolve({ delivered: false, httpStatus: null, error: err.message });
    });

    req.write(rawBuffer);
    req.end();
  });
}

function scheduleCallbackDeliveries(record, delayMs, duplicateCount) {
  const totalDeliveries = 1 + duplicateCount;
  for (let i = 0; i < totalDeliveries; i += 1) {
    const scheduledDelay = delayMs + i * DUPLICATE_INTERVAL_MS;
    const timer = setTimeout(async () => {
      record.callbackAttempts += 1;
      const result = await postSignedCallback(record);
      if (result.delivered) {
        record.lastDeliveryStatus = 'DELIVERED';
      } else {
        record.lastDeliveryStatus = 'FAILED';
      }
    }, scheduledDelay);
    // Allow graceful shutdown without hanging indefinitely on long timers.
    if (typeof timer.unref === 'function') {
      timer.unref();
    }
  }
}

async function handleAdminConfig(req, res) {
  let body;
  try {
    body = await readJsonBody(req);
  } catch (err) {
    sendJson(res, err.statusCode || 400, { error: 'INVALID_REQUEST', message: err.message });
    return;
  }

  if (body.outcome !== undefined) {
    const parsedOutcome = parseOutcome(body.outcome);
    if (!parsedOutcome) {
      sendJson(res, 400, {
        error: 'INVALID_REQUEST',
        message: 'outcome must be "success" or "failed"',
      });
      return;
    }
  }

  if (body.callbackDelayMs !== undefined) {
    if (!Number.isInteger(body.callbackDelayMs) || body.callbackDelayMs < 0) {
      sendJson(res, 400, {
        error: 'INVALID_REQUEST',
        message: 'callbackDelayMs must be a non-negative integer',
      });
      return;
    }
  }

  if (body.duplicateCount !== undefined) {
    if (!Number.isInteger(body.duplicateCount) || body.duplicateCount < 0) {
      sendJson(res, 400, {
        error: 'INVALID_REQUEST',
        message: 'duplicateCount must be a non-negative integer',
      });
      return;
    }
  }

  if (body.outcome !== undefined) {
    adminConfig.outcome = parseOutcome(body.outcome);
  }
  if (body.callbackDelayMs !== undefined) {
    adminConfig.callbackDelayMs = body.callbackDelayMs;
  }
  if (body.duplicateCount !== undefined) {
    adminConfig.duplicateCount = body.duplicateCount;
  }

  sendJson(res, 200, {
    outcome: adminConfig.outcome,
    callbackDelayMs: adminConfig.callbackDelayMs,
    duplicateCount: adminConfig.duplicateCount,
  });
}

async function handlePostTopup(req, res) {
  let body;
  try {
    body = await readJsonBody(req);
  } catch (err) {
    sendJson(res, err.statusCode || 400, { error: 'INVALID_REQUEST', message: err.message });
    return;
  }

  const reference = typeof body.reference === 'string' ? body.reference.trim() : '';
  const mobileNumber = typeof body.mobileNumber === 'string' ? body.mobileNumber.trim() : '';
  const amountPiasters = parseDecimalToPiasters(body.amount);

  if (!reference) {
    sendJson(res, 400, {
      error: 'INVALID_REQUEST',
      message: 'reference is required and must be a non-empty string',
    });
    return;
  }

  if (!EGYPTIAN_MOBILE_REGEX.test(mobileNumber)) {
    sendJson(res, 400, {
      error: 'INVALID_REQUEST',
      message: 'mobileNumber must be a valid Egyptian mobile number matching ^01[0125][0-9]{8}$',
    });
    return;
  }

  if (amountPiasters === null || amountPiasters <= 0n) {
    sendJson(res, 400, {
      error: 'INVALID_REQUEST',
      message: 'amount must be a positive decimal string with up to 2 decimal places (e.g. "50.00")',
    });
    return;
  }

  // Idempotent replay by PayLink reference.
  if (topupsByRef.has(reference)) {
    sendJson(res, 202, { status: 'accepted', reference });
    return;
  }

  sequence += 1;
  const now = new Date();
  const billerReference = `TUN-${String(sequence).padStart(6, '0')}`;
  const eventId = `TUN-EVT-${String(sequence).padStart(6, '0')}`;
  const amountStr = formatPiastersToDecimal(amountPiasters);
  const outcome = adminConfig.outcome;
  const callbackTimestamp = now.toISOString();

  const callbackPayload = {
    eventId,
    reference,
    billerReference,
    mobileNumber,
    amount: amountStr,
    currency: CURRENCY,
    status: outcome,
    timestamp: callbackTimestamp,
  };
  const callbackRawBuffer = Buffer.from(JSON.stringify(callbackPayload), 'utf8');
  const callbackSignature = signRawBody(callbackRawBuffer);

  const record = {
    reference,
    billerReference,
    eventId,
    mobileNumber,
    amountPiasters,
    currency: CURRENCY,
    outcome,
    acceptedAt: now.toISOString(),
    callbackTimestamp,
    businessDate: formatCairoBusinessDate(now),
    callbackRawBuffer,
    callbackSignature,
    callbackAttempts: 0,
    lastDeliveryStatus: 'SCHEDULED',
  };

  topupsByRef.set(reference, record);
  scheduleCallbackDeliveries(record, adminConfig.callbackDelayMs, adminConfig.duplicateCount);

  sendJson(res, 202, { status: 'accepted', reference });
}

async function handleResendCallback(res, reference) {
  const record = topupsByRef.get(reference);
  if (!record) {
    sendJson(res, 404, {
      error: 'TOPUP_NOT_FOUND',
      message: `No top-up found for reference ${reference}`,
    });
    return;
  }

  record.callbackAttempts += 1;
  const result = await postSignedCallback(record);
  record.lastDeliveryStatus = result.delivered ? 'DELIVERED' : 'FAILED';

  sendJson(res, 200, {
    reference: record.reference,
    eventId: record.eventId,
    status: record.outcome,
    delivered: result.delivered,
    httpStatus: result.httpStatus,
    callbackAttempts: record.callbackAttempts,
  });
}

function handleSettlement(res, dateStr) {
  if (!isValidCalendarDate(dateStr)) {
    sendJson(res, 400, {
      error: 'INVALID_DATE',
      message: 'date must be a valid calendar date in YYYY-MM-DD format',
    });
    return;
  }

  const transactions = [];
  for (const record of topupsByRef.values()) {
    if (record.businessDate === dateStr) {
      transactions.push({
        reference: record.reference,
        billerReference: record.billerReference,
        eventId: record.eventId,
        mobileNumber: record.mobileNumber,
        amount: formatPiastersToDecimal(record.amountPiasters),
        currency: record.currency,
        status: record.outcome,
        acceptedAt: record.acceptedAt,
        callbackTimestamp: record.callbackTimestamp,
      });
    }
  }

  sendJson(res, 200, {
    billerCode: 'TOPUPNET',
    businessDate: dateStr,
    currency: CURRENCY,
    recordCount: transactions.length,
    transactions,
  });
}

const server = http.createServer(async (req, res) => {
  try {
    const parsedUrl = new URL(req.url, `http://${req.headers.host || 'localhost'}`);
    const pathname = parsedUrl.pathname;
    const method = req.method;

    if (method === 'GET' && pathname === '/health') {
      sendJson(res, 200, { status: 'UP' });
      return;
    }

    if (method === 'POST' && pathname === '/admin/config') {
      await handleAdminConfig(req, res);
      return;
    }

    const resendMatch = /^\/admin\/callbacks\/([^/]+)\/resend$/.exec(pathname);
    if (method === 'POST' && resendMatch) {
      await handleResendCallback(res, decodeURIComponent(resendMatch[1]));
      return;
    }

    if (method === 'POST' && pathname === '/api/v1/topups') {
      await handlePostTopup(req, res);
      return;
    }

    const settlementMatch = /^\/settlement\/([^/]+)$/.exec(pathname);
    if (method === 'GET' && settlementMatch) {
      handleSettlement(res, decodeURIComponent(settlementMatch[1]));
      return;
    }

    sendJson(res, 404, { error: 'NOT_FOUND', message: `Route not found: ${method} ${pathname}` });
  } catch (err) {
    console.error('[mock-topupnet] Unhandled request error:', err);
    if (!res.headersSent) {
      sendJson(res, 500, { error: 'INTERNAL_ERROR', message: 'Unexpected mock server error' });
    }
  }
});

server.listen(PORT, () => {
  console.log(
    `[mock-topupnet] listening on port ${PORT} (callbackUrl=${CALLBACK_URL}, secretSource=${HAS_CUSTOM_SECRET ? 'env' : 'dev-default'})`
  );
});

function shutdown(signal) {
  console.log(`[mock-topupnet] received ${signal}, shutting down`);
  server.close(() => process.exit(0));
}

process.on('SIGTERM', () => shutdown('SIGTERM'));
process.on('SIGINT', () => shutdown('SIGINT'));
