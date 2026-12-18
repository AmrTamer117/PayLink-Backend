import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import exec from 'k6/execution';

/*
 * Full run: 100 payment workflows/s x 60s = 6,000 payments (1 inquiry + 1 payment per workflow
 * = 200 HTTP requests/s, 12,000 HTTP requests total; NFR-03).
 * PAYLINK_WALLET_POOL (inline JSON) or PAYLINK_WALLET_POOL_FILE (path to JSON file)
 * provides fixtures keyed by biller code. Each wallet contains:
 * { "token": "<customer JWT>", "billerId": 1, "serviceId": 1,
 *   "inputValues": { "meterNumber": "10000004" } }
 * TOPUPNET entries also require "amount": "10.00".
 * Provide enough funded customer fixtures to stay within wallet and daily limits
 * (generate 240 wallets = 80/biller with: node load-test/prepare-wallet-pool.mjs --out /tmp/wallet-pool.json).
 *
 * API smoke: PAYLINK_SMOKE=1 runs one workflow/s for 5s against the loopback API.
 * Offline smoke: PAYLINK_SMOKE=1 PAYLINK_DRY_RUN=1 runs the k6 scenario without HTTP.
 */
const BILLER_CODES = ['ELECTROCO', 'AQUACO', 'TOPUPNET'];
const SMOKE = __ENV.PAYLINK_SMOKE === '1';
const DRY_RUN = __ENV.PAYLINK_DRY_RUN === '1';
const RAW_WALLET_POOL = __ENV.PAYLINK_WALLET_POOL
  || (__ENV.PAYLINK_WALLET_POOL_FILE ? open(__ENV.PAYLINK_WALLET_POOL_FILE) : '');
const ITERATIONS_PER_SECOND = SMOKE ? 1 : 100;
const DURATION_SECONDS = SMOKE ? 5 : 60;
const REQUESTS_PER_WORKFLOW = 2;
const REQUESTS_PER_SECOND = ITERATIONS_PER_SECOND * REQUESTS_PER_WORKFLOW;
const EXPECTED_WORKFLOWS = ITERATIONS_PER_SECOND * DURATION_SECONDS;
const EXPECTED_HTTP_REQUESTS = EXPECTED_WORKFLOWS * REQUESTS_PER_WORKFLOW;
const paymentWorkflows = new Counter('payment_workflows');
const dryRunIterations = new Counter('dry_run_iterations');

const preAllocatedVUs = SMOKE ? 1 : 150;
const maxVUs = SMOKE ? 1 : 600;

export const options = {
  scenarios: {
    paylink_biller_workflow: {
      executor: 'constant-arrival-rate',
      rate: ITERATIONS_PER_SECOND,
      timeUnit: '1s',
      duration: `${DURATION_SECONDS}s`,
      preAllocatedVUs,
      maxVUs,
    },
  },
  thresholds: DRY_RUN
    ? {
      dropped_iterations: ['count==0'],
      dry_run_iterations: [`count==${EXPECTED_WORKFLOWS}`],
    }
    : {
      checks: ['rate>0.99'],
      dropped_iterations: ['count==0'],
      http_req_failed: ['rate<0.01'],
      http_reqs: [`count==${EXPECTED_HTTP_REQUESTS}`],
      payment_workflows: [`count==${EXPECTED_WORKFLOWS}`],
    },
};

function isObject(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

function validateTarget(baseUrl) {
  const match = /^(https?):\/\/(localhost|127\.0\.0\.1|\[::1\])(?::(\d{1,5}))?(\/[^\\\s?#]*)?$/i
    .exec(baseUrl);
  if (!match
      || match[0] !== baseUrl
      || (match[3] !== undefined && Number(match[3]) > 65535)
      || /%(?![0-9a-f]{2})/i.test(baseUrl)) {
    throw new Error('Load test target must be an HTTP(S) loopback URL without credentials or query');
  }

  const protocol = match[1].toLowerCase();
  const hostname = match[2].toLowerCase();
  const port = match[3] === undefined ? '' : `:${match[3]}`;
  const path = (match[4] || '').replace(/\/+$/, '');
  return `${protocol}://${hostname}${port}${path}`;
}

function parseWalletPool() {
  if (!RAW_WALLET_POOL) {
    throw new Error(
      'PAYLINK_WALLET_POOL or PAYLINK_WALLET_POOL_FILE is required; '
        + 'generate fixtures with: node load-test/prepare-wallet-pool.mjs',
    );
  }

  let pool;
  try {
    pool = JSON.parse(RAW_WALLET_POOL);
  } catch {
    throw new Error('PAYLINK_WALLET_POOL must contain valid JSON');
  }

  if (!isObject(pool)) {
    throw new Error('PAYLINK_WALLET_POOL must be an object keyed by biller code');
  }

  for (const billerCode of BILLER_CODES) {
    const wallets = pool[billerCode];
    if (!Array.isArray(wallets) || wallets.length === 0) {
      throw new Error(`PAYLINK_WALLET_POOL must include at least one ${billerCode} wallet`);
    }

    for (const wallet of wallets) {
      if (!isObject(wallet)
          || typeof wallet.token !== 'string'
          || wallet.token.trim() === ''
          || !Number.isInteger(wallet.billerId)
          || wallet.billerId < 1
          || !Number.isInteger(wallet.serviceId)
          || wallet.serviceId < 1
          || !isObject(wallet.inputValues)) {
        throw new Error(
          `${billerCode} fixtures require token, positive billerId/serviceId, and inputValues`,
        );
      }

      if (billerCode === 'TOPUPNET'
          && (typeof wallet.amount !== 'string' || !/^\d+(\.\d{1,2})?$/.test(wallet.amount))) {
        throw new Error('TOPUPNET fixtures require a positive decimal amount string');
      }
    }
  }

  return pool;
}

export function setup() {
  const baseUrl = validateTarget(__ENV.PAYLINK_BASE_URL || 'http://127.0.0.1:8080');
  const walletsByBiller = DRY_RUN ? {} : parseWalletPool();
  const runId = `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;

  console.log(
    `PayLink ${DRY_RUN ? 'offline dry-run' : (SMOKE ? '5s smoke' : '60s benchmark')}: `
      + `${ITERATIONS_PER_SECOND} workflows/s (${REQUESTS_PER_SECOND} HTTP requests/s), `
      + `${DRY_RUN ? 'no HTTP requests' : `${EXPECTED_HTTP_REQUESTS} expected HTTP requests`}`,
  );
  if (!DRY_RUN) {
    console.log('Use AQUACO_MODE=benchmark when starting the local AquaCo mock.');
  }

  return { baseUrl, walletsByBiller, runId };
}

export default function (data) {
  const iteration = exec.scenario.iterationInTest;
  if (iteration >= EXPECTED_WORKFLOWS) {
    return;
  }

  if (DRY_RUN) {
    dryRunIterations.add(1);
    return;
  }

  const billerCode = BILLER_CODES[iteration % BILLER_CODES.length];
  const wallets = data.walletsByBiller[billerCode];
  const walletIndex = Math.floor(iteration / BILLER_CODES.length) % wallets.length;
  const wallet = wallets[walletIndex];
  const idempotencyKey = `paylink-k6-${data.runId}-${iteration}`;
  const headers = {
    Authorization: `Bearer ${wallet.token}`,
    'Content-Type': 'application/json',
  };
  const tags = { biller: billerCode };

  const inquiryPayload = {
    billerId: wallet.billerId,
    serviceId: wallet.serviceId,
    inputValues: wallet.inputValues,
  };
  if (wallet.amount !== undefined) {
    inquiryPayload.amount = wallet.amount;
  }

  const inquiryResponse = http.post(
    `${data.baseUrl}/api/v1/inquiries`,
    JSON.stringify(inquiryPayload),
    { headers, tags: { ...tags, operation: 'inquiry' } },
  );
  const inquiryCreated = check(inquiryResponse, {
    [`${billerCode} inquiry returns 201`]: (response) => response.status === 201,
  });
  if (!inquiryCreated) {
    return;
  }

  const inquiryId = inquiryResponse.json('inquiryId');
  if (!Number.isInteger(inquiryId) || inquiryId < 1) {
    check(null, {
      [`${billerCode} inquiry response includes inquiryId`]: () => false,
    });
    return;
  }

  const paymentResponse = http.post(
    `${data.baseUrl}/api/v1/payments`,
    JSON.stringify({ inquiryId }),
    {
      headers: { ...headers, 'Idempotency-Key': idempotencyKey },
      tags: { ...tags, operation: 'payment' },
    },
  );
  const paymentCreated = check(paymentResponse, {
    [`${billerCode} payment returns 201`]: (response) => response.status === 201,
  });
  if (paymentCreated) {
    paymentWorkflows.add(1, tags);
  }
}
