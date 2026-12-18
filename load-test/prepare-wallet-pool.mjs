#!/usr/bin/env node
'use strict';

/**
 * Provisions pre-funded customer wallets through PayLink's public REST APIs
 * and outputs the PAYLINK_WALLET_POOL JSON consumed by load-test/paylink-load.js.
 *
 * Usage:
 *   node load-test/prepare-wallet-pool.mjs --out wallet-pool.json
 *   WALLETS_PER_BILLER=30 PAYLINK_BASE_URL=http://127.0.0.1:8080 node load-test/prepare-wallet-pool.mjs --out wallet-pool.json
 *
 * Security / Integrity notes:
 *   - Targets loopback URLs only.
 *   - Never logs JWT tokens or passwords.
 *   - Uses PayLink's real /api/v1/auth/register, /api/v1/wallets/me/top-up/card,
 *     and /api/v1/billers APIs so every ledger balance and audit row is legitimate.
 */

import fs from 'node:fs';
import crypto from 'node:crypto';

const BILLER_FIXTURES = {
  ELECTROCO: {
    topUpAmount: '2500.00',
    inputValues: { meterNumber: '10000004' }, // 42.25 EGP + 2.50 fee = 44.75 EGP/payment
  },
  AQUACO: {
    topUpAmount: '3500.00',
    inputValues: { subscriberNumber: 'WTR-100004' }, // 85.00 EGP + 2.50 fee = 87.50 EGP/payment
  },
  TOPUPNET: {
    topUpAmount: '1000.00',
    inputValues: { mobileNumber: '01012345678' }, // 10.00 EGP + 1.00 min fee = 11.00 EGP/payment
    amount: '10.00',
  },
};

function parseArgs(argv) {
  let outFile = process.env.PAYLINK_WALLET_POOL_OUT || '';
  for (let i = 0; i < argv.length; i += 1) {
    if ((argv[i] === '--out' || argv[i] === '-o') && argv[i + 1]) {
      outFile = argv[i + 1];
      i += 1;
    }
  }
  return { outFile };
}

function validateLoopbackBaseUrl(rawUrl) {
  const match = /^(https?):\/\/(localhost|127\.0\.0\.1|\[::1\])(?::(\d{1,5}))?(\/[^\\\s?#]*)?$/i
    .exec(rawUrl);
  if (!match || match[0] !== rawUrl || (match[3] !== undefined && Number(match[3]) > 65535)) {
    throw new Error(`PAYLINK_BASE_URL must be an HTTP(S) loopback URL, got: ${rawUrl}`);
  }
  const protocol = match[1].toLowerCase();
  const host = match[2].toLowerCase();
  const port = match[3] ? `:${match[3]}` : '';
  const path = (match[4] || '').replace(/\/+$/, '');
  return `${protocol}://${host}${port}${path}`;
}

async function requestJson(url, options = {}) {
  const response = await fetch(url, options);
  const text = await response.text();
  let body = null;
  if (text) {
    try {
      body = JSON.parse(text);
    } catch {
      body = { raw: text };
    }
  }
  if (!response.ok) {
    throw new Error(`HTTP ${response.status} from ${options.method || 'GET'} ${url}: ${text}`);
  }
  return body;
}

async function registerAndFundCustomer(baseUrl, runSeed, index, topUpAmount) {
  const phonePrefix = '012';
  const suffix = String((runSeed * 1000 + index) % 100000000).padStart(8, '0');
  const phoneNumber = `${phonePrefix}${suffix}`;
  const email = `loadtest.${runSeed}.${index}@paylink.eg`;
  const password = `LoadTest${runSeed}A!`;

  const auth = await requestJson(`${baseUrl}/api/v1/auth/register`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      fullName: 'Load Test Customer',
      phoneNumber,
      email,
      password,
      preferredLanguage: 'EN',
    }),
  });

  if (!auth || typeof auth.accessToken !== 'string' || !auth.accessToken) {
    throw new Error(`Registration succeeded without accessToken for index ${index}`);
  }

  await requestJson(`${baseUrl}/api/v1/wallets/me/top-up/card`, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${auth.accessToken}`,
      'Content-Type': 'application/json',
    },
    body: JSON.stringify({
      amount: topUpAmount,
      cardNumber: '4111111111111111',
      simulateFailure: false,
    }),
  });

  return { userId: auth.userId, token: auth.accessToken };
}

async function resolveCatalog(baseUrl, bearerToken) {
  const headers = { Authorization: `Bearer ${bearerToken}` };
  const catalog = await requestJson(`${baseUrl}/api/v1/billers`, { headers });
  const billers = Array.isArray(catalog?.billers) ? catalog.billers : [];
  const resolved = {};

  for (const code of Object.keys(BILLER_FIXTURES)) {
    const summary = billers.find((b) => b.code === code);
    if (!summary) {
      throw new Error(`Active biller ${code} not found in /api/v1/billers`);
    }
    const detail = await requestJson(`${baseUrl}/api/v1/billers/${summary.id}`, { headers });
    const activeService = Array.isArray(detail?.services)
      ? detail.services.find((s) => s.status === 'ACTIVE') || detail.services[0]
      : null;
    if (!activeService) {
      throw new Error(`No active service found for biller ${code} (id=${summary.id})`);
    }
    resolved[code] = { billerId: summary.id, serviceId: activeService.id };
  }

  return resolved;
}

async function runWithConcurrency(items, limit, worker) {
  const results = new Array(items.length);
  let cursor = 0;

  async function next() {
    while (cursor < items.length) {
      const current = cursor;
      cursor += 1;
      results[current] = await worker(items[current], current);
    }
  }

  const workers = Array.from({ length: Math.min(limit, items.length) }, () => next());
  await Promise.all(workers);
  return results;
}

async function main() {
  const { outFile } = parseArgs(process.argv.slice(2));
  const baseUrl = validateLoopbackBaseUrl(process.env.PAYLINK_BASE_URL || 'http://127.0.0.1:8080');
  const walletsPerBiller = Number.parseInt(process.env.WALLETS_PER_BILLER || '80', 10);
  const concurrency = Number.parseInt(process.env.PROVISION_CONCURRENCY || '10', 10);

  if (!Number.isInteger(walletsPerBiller) || walletsPerBiller < 1) {
    throw new Error('WALLETS_PER_BILLER must be a positive integer');
  }

  const runSeed = crypto.randomInt(10000, 99999);
  const billerCodes = Object.keys(BILLER_FIXTURES);
  const tasks = [];
  let seq = 0;
  for (const code of billerCodes) {
    for (let i = 0; i < walletsPerBiller; i += 1) {
      tasks.push({ code, seq, topUpAmount: BILLER_FIXTURES[code].topUpAmount });
      seq += 1;
    }
  }

  console.error(
    `Provisioning ${tasks.length} pre-funded wallets (${walletsPerBiller}/biller) against ${baseUrl}...`,
  );

  const provisioned = await runWithConcurrency(tasks, concurrency, async (task) => {
    const customer = await registerAndFundCustomer(baseUrl, runSeed, task.seq, task.topUpAmount);
    return { code: task.code, ...customer };
  });

  const catalog = await resolveCatalog(baseUrl, provisioned[0].token);
  const pool = { ELECTROCO: [], AQUACO: [], TOPUPNET: [] };

  for (const entry of provisioned) {
    const fixture = BILLER_FIXTURES[entry.code];
    const walletEntry = {
      token: entry.token,
      billerId: catalog[entry.code].billerId,
      serviceId: catalog[entry.code].serviceId,
      inputValues: fixture.inputValues,
    };
    if (fixture.amount !== undefined) {
      walletEntry.amount = fixture.amount;
    }
    pool[entry.code].push(walletEntry);
  }

  const serialized = JSON.stringify(pool);
  if (outFile) {
    fs.writeFileSync(outFile, serialized, { encoding: 'utf8', mode: 0o600 });
    console.error(
      `Wrote ${tasks.length} wallet fixtures to ${outFile} (ELECTROCO=${pool.ELECTROCO.length}, `
        + `AQUACO=${pool.AQUACO.length}, TOPUPNET=${pool.TOPUPNET.length}).`,
    );
  } else {
    process.stdout.write(serialized);
    console.error(
      `Provisioned ${tasks.length} wallet fixtures (ELECTROCO=${pool.ELECTROCO.length}, `
        + `AQUACO=${pool.AQUACO.length}, TOPUPNET=${pool.TOPUPNET.length}).`,
    );
  }
}

main().catch((err) => {
  console.error(`Failed to prepare wallet pool: ${err.message}`);
  process.exit(1);
});
