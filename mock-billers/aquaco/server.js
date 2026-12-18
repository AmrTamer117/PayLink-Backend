'use strict';

/**
 * PayLink Mock Biller Server — AquaCo (SOAP-style XML over HTTP, port 8082)
 *
 * Contract:
 *   POST /aquaco/ws            - SOAP-style XML endpoint (Content-Type: text/xml)
 *                                Dispatches on the root operation element inside <Envelope>/<Body>:
 *                                  1. <WaterBillInquiryRequest>
 *                                       <SubscriberRef>WTR-100001</SubscriberRef>
 *                                     -> <WaterBillInquiryResponse> (SubscriberRef, AccountHolder,
 *                                        DueAmount, CurrencyCode, BillingCycle, BillState)
 *                                  2. <WaterBillPaymentRequest>
 *                                       <ExternalTxnId>PAY-AQ-001</ExternalTxnId>
 *                                       <SubscriberRef>WTR-100001</SubscriberRef>
 *                                       <PaidAmount>200.00</PaidAmount>
 *                                     -> <WaterBillPaymentResponse> (ExternalTxnId, AquaReceiptNo,
 *                                        SubscriberRef, PaidAmount, CurrencyCode, PaymentOutcome,
 *                                        ConfirmedAt, SettlementDate)
 *                                     Idempotent by ExternalTxnId.
 *                                     Refuses overpayment (PaidAmount > DueAmount) with HTTP 422
 *                                     and fault code AQ_ERR_OVERPAYMENT_REJECTED (Hard Case #3).
 *                                  3. <WaterPaymentStatusRequest>
 *                                       <ExternalTxnId>PAY-AQ-001</ExternalTxnId>
 *                                     -> <WaterPaymentStatusResponse>
 *   GET  /settlement/{date}    - Daily XML settlement report (YYYY-MM-DD, Africa/Cairo cutoff)
 *   GET  /admin/config         - Read current runtime fault-injection config (never delayed)
 *   POST /admin/config         - Runtime control (never delayed):
 *                                  { "refusePayments": true|false,
 *                                    "refusalErrorCode": "AQ_ERR_OVERPAYMENT_REJECTED",
 *                                    "mode": "normal"|"benchmark" }
 *   GET  /health               - Liveness check: 200 {"status":"UP"} (never delayed)
 *
 * AquaCo XML Fault Codes (<soap:Fault><detail><aq:AquaCoFault><aq:ErrorCode>):
 *   AQ_ERR_MALFORMED_XML         (HTTP 400) - Unparseable or invalid XML envelope
 *   AQ_ERR_INVALID_REQUEST       (HTTP 400) - Missing/invalid request fields or amount format
 *   AQ_ERR_UNSUPPORTED_OPERATION (HTTP 400) - Unknown SOAP body operation element
 *   AQ_ERR_INVALID_DATE          (HTTP 400) - Invalid YYYY-MM-DD calendar date on /settlement
 *   AQ_ERR_SUBSCRIBER_NOT_FOUND  (HTTP 404) - Unknown AquaCo subscriber reference
 *   AQ_ERR_TXN_NOT_FOUND         (HTTP 404) - Unknown ExternalTxnId on status query
 *   AQ_ERR_OVERPAYMENT_REJECTED  (HTTP 422) - PaidAmount exceeds DueAmount (Hard Case #3)
 *
 * Delay Configuration (Environment Variables):
 *   PORT                 - Listening port (default: 8082)
 *   AQUACO_MODE          - "normal" (default) or "benchmark" (sets delay to 0ms for load tests)
 *   AQUACO_DELAY_MIN_MS  - Minimum live-call delay in ms (default: 2000)
 *   AQUACO_DELAY_MAX_MS  - Maximum live-call delay in ms (default: 4000)
 *
 * Money Rule:
 *   All amounts are decimal strings (e.g. "200.00") parsed into BigInt integer piasters.
 *   Zero floating-point parsing or arithmetic is used for money.
 */

const http = require('node:http');

const SOAP_NS = 'http://schemas.xmlsoap.org/soap/envelope/';
const AQUACO_NS = 'http://aquaco.eg/ws/v1';
const CURRENCY = 'EGP';
const MAX_BODY_BYTES = 1024 * 1024;
const DECIMAL_AMOUNT_REGEX = /^\d+(?:\.\d{1,2})?$/;
const ISO_DATE_REGEX = /^(\d{4})-(\d{2})-(\d{2})$/;

const PORT = Number.parseInt(process.env.PORT || '8082', 10);
const AQUACO_MODE = (process.env.AQUACO_MODE || 'normal').trim().toLowerCase();
const DELAY_MIN_MS = parseNonNegativeInt(process.env.AQUACO_DELAY_MIN_MS, 2000);
const DELAY_MAX_MS = Math.max(DELAY_MIN_MS, parseNonNegativeInt(process.env.AQUACO_DELAY_MAX_MS, 4000));

const CAIRO_DATE_FORMATTER = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Africa/Cairo',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
});

// ============================================================================
// MOCK DATA — Seed water bills for local and integration testing only.
// Optional override via MOCK_BILLS_JSON environment variable (JSON array).
// ============================================================================
const DEFAULT_MOCK_BILLS = [
  {
    subscriberRef: 'WTR-100001',
    accountHolder: 'Hassan Ibrahim (Mock)',
    dueAmount: '200.00',
    billingCycle: '2026-12',
  },
  {
    subscriberRef: 'WTR-100002',
    accountHolder: 'Nadia Samir (Mock)',
    dueAmount: '145.50',
    billingCycle: '2026-12',
  },
  {
    subscriberRef: 'WTR-100003',
    accountHolder: 'Youssef Adel (Mock)',
    dueAmount: '310.75',
    billingCycle: '2026-12',
  },
  {
    subscriberRef: 'WTR-100004',
    accountHolder: 'Laila Mansour (Mock)',
    dueAmount: '85.00',
    billingCycle: '2026-12',
  },
  {
    subscriberRef: 'WTR-100005',
    accountHolder: 'Omar Fathy (Mock)',
    dueAmount: '520.25',
    billingCycle: '2026-12',
  },
  {
    subscriberRef: 'WTR-999999',
    accountHolder: 'Refusal Demo Subscriber (Mock)',
    dueAmount: '200.00',
    billingCycle: '2026-12',
    alwaysRefuse: true,
  },
];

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
    throw new Error('MOCK_BILLS_JSON must be a JSON array');
  }

  const map = new Map();
  for (const item of source) {
    const dueAmountPiasters = parseDecimalToPiasters(item.dueAmount);
    if (!item.subscriberRef || dueAmountPiasters === null || dueAmountPiasters <= 0n) {
      throw new Error(`Invalid AquaCo mock bill entry: ${item.subscriberRef}`);
    }
    map.set(String(item.subscriberRef), {
      subscriberRef: String(item.subscriberRef),
      accountHolder: String(item.accountHolder || 'Mock Subscriber'),
      dueAmountPiasters,
      currencyCode: CURRENCY,
      billingCycle: String(item.billingCycle || '2026-12'),
      alwaysRefuse: Boolean(item.alwaysRefuse),
    });
  }
  return map;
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

function xmlEscape(value) {
  return String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;');
}

function xmlUnescape(value) {
  return value
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&apos;/g, "'")
    .replace(/&amp;/g, '&');
}

function localName(tagName) {
  const idx = tagName.indexOf(':');
  return idx >= 0 ? tagName.slice(idx + 1) : tagName;
}

/**
 * Strict lightweight XML tree parser for SOAP-style envelopes.
 * Rejects unclosed tags, mismatched closing tags, stray angle brackets, or empty input.
 */
function parseXml(rawXml) {
  if (typeof rawXml !== 'string') {
    throw new Error('XML payload must be a string');
  }

  let xml = rawXml.trim();
  if (!xml) {
    throw new Error('XML payload is empty');
  }

  // Remove optional UTF-8 BOM, XML declaration, and comments.
  xml = xml.replace(/^\uFEFF/, '');
  xml = xml.replace(/^<\?xml[\s\S]*?\?>\s*/i, '');
  xml = xml.replace(/<!--[\s\S]*?-->/g, '').trim();

  if (!xml.startsWith('<')) {
    throw new Error('XML payload must start with a root element');
  }

  const stack = [];
  let root = null;
  let pos = 0;

  while (pos < xml.length) {
    const lt = xml.indexOf('<', pos);
    if (lt === -1) {
      const trailing = xml.slice(pos).trim();
      if (trailing.length > 0) {
        throw new Error('Unexpected trailing text outside root element');
      }
      break;
    }

    if (lt > pos) {
      const textChunk = xml.slice(pos, lt);
      if (stack.length === 0) {
        if (textChunk.trim().length > 0) {
          throw new Error('Unexpected text outside root element');
        }
      } else {
        stack[stack.length - 1].text += xmlUnescape(textChunk);
      }
    }

    const gt = xml.indexOf('>', lt + 1);
    if (gt === -1) {
      throw new Error('Unclosed XML tag');
    }

    const rawTag = xml.slice(lt + 1, gt).trim();
    if (!rawTag || rawTag.includes('<')) {
      throw new Error('Malformed XML tag syntax');
    }

    if (rawTag.startsWith('/')) {
      const closeName = rawTag.slice(1).trim();
      if (!/^[A-Za-z_][\w:.-]*$/.test(closeName)) {
        throw new Error(`Invalid closing tag name: ${closeName}`);
      }
      if (stack.length === 0) {
        throw new Error(`Unexpected closing tag </${closeName}>`);
      }
      const openNode = stack.pop();
      if (openNode.name !== closeName) {
        throw new Error(`Mismatched closing tag </${closeName}> for <${openNode.name}>`);
      }
    } else {
      const selfClosing = rawTag.endsWith('/');
      const tagContent = selfClosing ? rawTag.slice(0, -1).trim() : rawTag;
      const nameMatch = /^([A-Za-z_][\w:.-]*)(?:\s+[\s\S]*)?$/.exec(tagContent);
      if (!nameMatch) {
        throw new Error(`Invalid opening tag: <${rawTag}>`);
      }
      const tagName = nameMatch[1];
      const node = {
        name: tagName,
        localName: localName(tagName),
        children: [],
        text: '',
      };

      if (stack.length === 0) {
        if (root !== null) {
          throw new Error('Multiple root XML elements are not allowed');
        }
        root = node;
      } else {
        stack[stack.length - 1].children.push(node);
      }

      if (!selfClosing) {
        stack.push(node);
      }
    }

    pos = gt + 1;
  }

  if (stack.length > 0) {
    throw new Error(`Unclosed XML element <${stack[stack.length - 1].name}>`);
  }
  if (root === null) {
    throw new Error('Missing root XML element');
  }

  return root;
}

function getChild(node, childLocalName) {
  return node.children.find((c) => c.localName === childLocalName) || null;
}

function getChildText(node, childLocalName) {
  const child = getChild(node, childLocalName);
  return child ? child.text.trim() : '';
}

function wrapSoapEnvelope(bodyXml) {
  return (
    '<?xml version="1.0" encoding="UTF-8"?>\n' +
    `<soap:Envelope xmlns:soap="${SOAP_NS}" xmlns:aq="${AQUACO_NS}">\n` +
    '  <soap:Body>\n' +
    `${bodyXml}\n` +
    '  </soap:Body>\n' +
    '</soap:Envelope>\n'
  );
}

function buildSoapFault(errorCode, message, faultCode = 'soap:Client') {
  const body =
    '    <soap:Fault>\n' +
    `      <faultcode>${xmlEscape(faultCode)}</faultcode>\n` +
    `      <faultstring>${xmlEscape(message)}</faultstring>\n` +
    '      <detail>\n' +
    '        <aq:AquaCoFault>\n' +
    `          <aq:ErrorCode>${xmlEscape(errorCode)}</aq:ErrorCode>\n` +
    `          <aq:ErrorMessage>${xmlEscape(message)}</aq:ErrorMessage>\n` +
    '        </aq:AquaCoFault>\n' +
    '      </detail>\n' +
    '    </soap:Fault>';
  return wrapSoapEnvelope(body);
}

function buildPaymentResponseBody(rootTag, record) {
  return (
    `    <aq:${rootTag}>\n` +
    `      <aq:ExternalTxnId>${xmlEscape(record.externalTxnId)}</aq:ExternalTxnId>\n` +
    `      <aq:AquaReceiptNo>${xmlEscape(record.aquaReceiptNo)}</aq:AquaReceiptNo>\n` +
    `      <aq:SubscriberRef>${xmlEscape(record.subscriberRef)}</aq:SubscriberRef>\n` +
    `      <aq:PaidAmount>${xmlEscape(formatPiastersToDecimal(record.paidAmountPiasters))}</aq:PaidAmount>\n` +
    `      <aq:CurrencyCode>${xmlEscape(record.currencyCode)}</aq:CurrencyCode>\n` +
    `      <aq:PaymentOutcome>${xmlEscape(record.paymentOutcome)}</aq:PaymentOutcome>\n` +
    `      <aq:ConfirmedAt>${xmlEscape(record.confirmedAt)}</aq:ConfirmedAt>\n` +
    `      <aq:SettlementDate>${xmlEscape(record.settlementDate)}</aq:SettlementDate>\n` +
    `    </aq:${rootTag}>`
  );
}

function sendJson(res, statusCode, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
  });
  res.end(body);
}

function sendXml(res, statusCode, xmlBody) {
  res.writeHead(statusCode, {
    'Content-Type': 'text/xml; charset=utf-8',
    'Content-Length': Buffer.byteLength(xmlBody),
  });
  res.end(xmlBody);
}

function readRawBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let totalBytes = 0;

    req.on('data', (chunk) => {
      totalBytes += chunk.length;
      if (totalBytes > MAX_BODY_BYTES) {
        reject(Object.assign(new Error('Request body exceeds maximum allowed size'), { statusCode: 413 }));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });

    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', (err) => reject(Object.assign(err, { statusCode: 400 })));
  });
}

const runtimeConfig = {
  refusePayments: false,
  refusalErrorCode: 'AQ_ERR_OVERPAYMENT_REJECTED',
  mode: AQUACO_MODE,
};

function computeDelayMs() {
  if (runtimeConfig.mode === 'benchmark' || DELAY_MAX_MS === 0) {
    return 0;
  }
  const span = DELAY_MAX_MS - DELAY_MIN_MS + 1;
  return DELAY_MIN_MS + Math.floor(Math.random() * span);
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

const bills = loadSeedBills();
const paymentsByTxnId = new Map();
let receiptSequence = 0;

function handleInquiry(res, opNode) {
  const subscriberRef = getChildText(opNode, 'SubscriberRef');
  if (!subscriberRef) {
    sendXml(res, 400, buildSoapFault('AQ_ERR_INVALID_REQUEST', 'SubscriberRef is required'));
    return;
  }

  const bill = bills.get(subscriberRef);
  if (!bill) {
    sendXml(
      res,
      404,
      buildSoapFault('AQ_ERR_SUBSCRIBER_NOT_FOUND', `Unknown AquaCo subscriber: ${subscriberRef}`)
    );
    return;
  }

  const body =
    '    <aq:WaterBillInquiryResponse>\n' +
    `      <aq:SubscriberRef>${xmlEscape(bill.subscriberRef)}</aq:SubscriberRef>\n` +
    `      <aq:AccountHolder>${xmlEscape(bill.accountHolder)}</aq:AccountHolder>\n` +
    `      <aq:DueAmount>${xmlEscape(formatPiastersToDecimal(bill.dueAmountPiasters))}</aq:DueAmount>\n` +
    `      <aq:CurrencyCode>${xmlEscape(bill.currencyCode)}</aq:CurrencyCode>\n` +
    `      <aq:BillingCycle>${xmlEscape(bill.billingCycle)}</aq:BillingCycle>\n` +
    '      <aq:BillState>OPEN</aq:BillState>\n' +
    '    </aq:WaterBillInquiryResponse>';

  sendXml(res, 200, wrapSoapEnvelope(body));
}

function handlePayment(res, opNode) {
  const externalTxnId = getChildText(opNode, 'ExternalTxnId');
  const subscriberRef = getChildText(opNode, 'SubscriberRef');
  const rawPaidAmount = getChildText(opNode, 'PaidAmount');
  const paidAmountPiasters = parseDecimalToPiasters(rawPaidAmount);

  if (!externalTxnId) {
    sendXml(res, 400, buildSoapFault('AQ_ERR_INVALID_REQUEST', 'ExternalTxnId is required'));
    return;
  }
  if (!subscriberRef) {
    sendXml(res, 400, buildSoapFault('AQ_ERR_INVALID_REQUEST', 'SubscriberRef is required'));
    return;
  }
  if (paidAmountPiasters === null || paidAmountPiasters <= 0n) {
    sendXml(
      res,
      400,
      buildSoapFault(
        'AQ_ERR_INVALID_REQUEST',
        'PaidAmount must be a positive decimal string with up to 2 decimal places (e.g. "200.00")'
      )
    );
    return;
  }

  // Idempotent replay by ExternalTxnId.
  if (paymentsByTxnId.has(externalTxnId)) {
    const existing = paymentsByTxnId.get(externalTxnId);
    sendXml(res, 200, wrapSoapEnvelope(buildPaymentResponseBody('WaterBillPaymentResponse', existing)));
    return;
  }

  const bill = bills.get(subscriberRef);
  if (!bill) {
    sendXml(
      res,
      404,
      buildSoapFault('AQ_ERR_SUBSCRIBER_NOT_FOUND', `Unknown AquaCo subscriber: ${subscriberRef}`)
    );
    return;
  }

  // Hard Case #3 / Demo Video #3: Refuse when runtime fault-injection toggle is enabled
  // or when paying the dedicated refusal demo subscriber (WTR-999999).
  if (runtimeConfig.refusePayments || bill.alwaysRefuse) {
    const errorCode = runtimeConfig.refusalErrorCode || 'AQ_ERR_OVERPAYMENT_REJECTED';
    const message = bill.alwaysRefuse
      ? `Payment refused by AquaCo billing engine for subscriber ${subscriberRef}`
      : `Simulated AquaCo payment refusal enabled for subscriber ${subscriberRef}`;
    sendXml(res, 422, buildSoapFault(errorCode, message));
    return;
  }

  // Hard Case #3: Reject payments exceeding the billed amount using integer piasters.
  if (paidAmountPiasters > bill.dueAmountPiasters) {
    const paidStr = formatPiastersToDecimal(paidAmountPiasters);
    const dueStr = formatPiastersToDecimal(bill.dueAmountPiasters);
    sendXml(
      res,
      422,
      buildSoapFault(
        'AQ_ERR_OVERPAYMENT_REJECTED',
        `Payment amount ${paidStr} EGP exceeds billed amount ${dueStr} EGP for subscriber ${subscriberRef}`
      )
    );
    return;
  }

  receiptSequence += 1;
  const now = new Date();
  const record = {
    externalTxnId,
    aquaReceiptNo: `AQC-${String(receiptSequence).padStart(6, '0')}`,
    subscriberRef,
    paidAmountPiasters,
    currencyCode: CURRENCY,
    paymentOutcome: 'CONFIRMED',
    confirmedAt: now.toISOString(),
    settlementDate: formatCairoBusinessDate(now),
  };

  paymentsByTxnId.set(externalTxnId, record);
  sendXml(res, 200, wrapSoapEnvelope(buildPaymentResponseBody('WaterBillPaymentResponse', record)));
}

function handleStatusQuery(res, opNode) {
  const externalTxnId = getChildText(opNode, 'ExternalTxnId');
  if (!externalTxnId) {
    sendXml(res, 400, buildSoapFault('AQ_ERR_INVALID_REQUEST', 'ExternalTxnId is required'));
    return;
  }

  const record = paymentsByTxnId.get(externalTxnId);
  if (!record) {
    sendXml(
      res,
      404,
      buildSoapFault('AQ_ERR_TXN_NOT_FOUND', `No AquaCo payment found for ExternalTxnId ${externalTxnId}`)
    );
    return;
  }

  sendXml(res, 200, wrapSoapEnvelope(buildPaymentResponseBody('WaterPaymentStatusResponse', record)));
}

async function handleSoapEndpoint(req, res) {
  let rawXml;
  try {
    rawXml = await readRawBody(req);
  } catch (err) {
    sendXml(res, err.statusCode || 400, buildSoapFault('AQ_ERR_INVALID_REQUEST', err.message));
    return;
  }

  const delayMs = computeDelayMs();
  if (delayMs > 0) {
    await sleep(delayMs);
  }

  let root;
  try {
    root = parseXml(rawXml);
  } catch (err) {
    sendXml(res, 400, buildSoapFault('AQ_ERR_MALFORMED_XML', `Malformed XML payload: ${err.message}`));
    return;
  }

  if (root.localName !== 'Envelope') {
    sendXml(
      res,
      400,
      buildSoapFault('AQ_ERR_MALFORMED_XML', `Expected SOAP Envelope root element, got <${root.name}>`)
    );
    return;
  }

  const bodyNode = getChild(root, 'Body');
  if (!bodyNode || bodyNode.children.length === 0) {
    sendXml(res, 400, buildSoapFault('AQ_ERR_MALFORMED_XML', 'SOAP Envelope must contain a non-empty Body'));
    return;
  }

  const operationNode = bodyNode.children[0];
  switch (operationNode.localName) {
    case 'WaterBillInquiryRequest':
      handleInquiry(res, operationNode);
      return;
    case 'WaterBillPaymentRequest':
      handlePayment(res, operationNode);
      return;
    case 'WaterPaymentStatusRequest':
      handleStatusQuery(res, operationNode);
      return;
    default:
      sendXml(
        res,
        400,
        buildSoapFault(
          'AQ_ERR_UNSUPPORTED_OPERATION',
          `Unsupported AquaCo operation: ${operationNode.localName}`
        )
      );
  }
}

function handleSettlement(res, dateStr) {
  if (!isValidCalendarDate(dateStr)) {
    sendXml(
      res,
      400,
      buildSoapFault('AQ_ERR_INVALID_DATE', 'date must be a valid calendar date in YYYY-MM-DD format')
    );
    return;
  }

  const matching = [];
  for (const record of paymentsByTxnId.values()) {
    if (record.settlementDate === dateStr) {
      matching.push(record);
    }
  }

  const txLines = matching.map(
    (record) =>
      '    <Transaction>\n' +
      `      <ExternalTxnId>${xmlEscape(record.externalTxnId)}</ExternalTxnId>\n` +
      `      <AquaReceiptNo>${xmlEscape(record.aquaReceiptNo)}</AquaReceiptNo>\n` +
      `      <SubscriberRef>${xmlEscape(record.subscriberRef)}</SubscriberRef>\n` +
      `      <PaidAmount>${xmlEscape(formatPiastersToDecimal(record.paidAmountPiasters))}</PaidAmount>\n` +
      `      <CurrencyCode>${xmlEscape(record.currencyCode)}</CurrencyCode>\n` +
      `      <PaymentOutcome>${xmlEscape(record.paymentOutcome)}</PaymentOutcome>\n` +
      `      <ConfirmedAt>${xmlEscape(record.confirmedAt)}</ConfirmedAt>\n` +
      '    </Transaction>'
  );

  const xmlReport =
    '<?xml version="1.0" encoding="UTF-8"?>\n' +
    `<AquaCoSettlementReport businessDate="${xmlEscape(dateStr)}" currency="${CURRENCY}" recordCount="${matching.length}">\n` +
    '  <Transactions>\n' +
    (txLines.length > 0 ? `${txLines.join('\n')}\n` : '') +
    '  </Transactions>\n' +
    '</AquaCoSettlementReport>\n';

  res.writeHead(200, {
    'Content-Type': 'text/xml; charset=utf-8',
    'Content-Disposition': `attachment; filename="aquaco-settlement-${dateStr}.xml"`,
    'Content-Length': Buffer.byteLength(xmlReport),
  });
  res.end(xmlReport);
}

async function handleAdminConfig(req, res) {
  if (req.method === 'GET') {
    sendJson(res, 200, { ...runtimeConfig });
    return;
  }

  let rawBody;
  try {
    rawBody = await readRawBody(req);
  } catch (err) {
    sendJson(res, err.statusCode || 400, { error: 'INVALID_REQUEST', message: err.message });
    return;
  }

  let body;
  try {
    body = rawBody.trim() ? JSON.parse(rawBody) : {};
  } catch {
    sendJson(res, 400, { error: 'INVALID_REQUEST', message: 'Request body must be valid JSON' });
    return;
  }

  if (body.refusePayments !== undefined && typeof body.refusePayments !== 'boolean') {
    sendJson(res, 400, { error: 'INVALID_REQUEST', message: 'refusePayments must be a boolean' });
    return;
  }
  if (body.refusalErrorCode !== undefined) {
    if (typeof body.refusalErrorCode !== 'string' || !body.refusalErrorCode.trim()) {
      sendJson(res, 400, { error: 'INVALID_REQUEST', message: 'refusalErrorCode must be a non-empty string' });
      return;
    }
  }
  if (body.mode !== undefined) {
    const normalizedMode = typeof body.mode === 'string' ? body.mode.trim().toLowerCase() : '';
    if (normalizedMode !== 'normal' && normalizedMode !== 'benchmark') {
      sendJson(res, 400, { error: 'INVALID_REQUEST', message: 'mode must be "normal" or "benchmark"' });
      return;
    }
    runtimeConfig.mode = normalizedMode;
  }
  if (body.refusePayments !== undefined) {
    runtimeConfig.refusePayments = body.refusePayments;
  }
  if (body.refusalErrorCode !== undefined) {
    runtimeConfig.refusalErrorCode = body.refusalErrorCode.trim();
  }

  sendJson(res, 200, { ...runtimeConfig });
}

const server = http.createServer(async (req, res) => {
  try {
    const parsedUrl = new URL(req.url, `http://${req.headers.host || 'localhost'}`);
    const pathname = parsedUrl.pathname;
    const method = req.method;

    // Health check and admin config are never delayed.
    if (method === 'GET' && pathname === '/health') {
      sendJson(res, 200, { status: 'UP' });
      return;
    }

    if ((method === 'GET' || method === 'POST') && pathname === '/admin/config') {
      await handleAdminConfig(req, res);
      return;
    }

    if (method === 'POST' && pathname === '/aquaco/ws') {
      await handleSoapEndpoint(req, res);
      return;
    }

    const settlementMatch = /^\/settlement\/([^/]+)$/.exec(pathname);
    if (method === 'GET' && settlementMatch) {
      handleSettlement(res, decodeURIComponent(settlementMatch[1]));
      return;
    }

    sendXml(
      res,
      404,
      buildSoapFault('AQ_ERR_NOT_FOUND', `Route not found: ${method} ${pathname}`)
    );
  } catch (err) {
    console.error('[mock-aquaco] Unhandled request error:', err);
    if (!res.headersSent) {
      sendXml(
        res,
        500,
        buildSoapFault('AQ_ERR_INTERNAL', 'Unexpected mock server error', 'soap:Server')
      );
    }
  }
});

server.listen(PORT, () => {
  console.log(
    `[mock-aquaco] listening on port ${PORT} (mode=${AQUACO_MODE}, delay=${DELAY_MIN_MS}-${DELAY_MAX_MS}ms, bills=${bills.size})`
  );
});

function shutdown(signal) {
  console.log(`[mock-aquaco] received ${signal}, shutting down`);
  server.close(() => process.exit(0));
}

process.on('SIGTERM', () => shutdown('SIGTERM'));
process.on('SIGINT', () => shutdown('SIGINT'));
