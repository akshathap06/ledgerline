// k6 load test against the Docker Compose stack.
//
//   docker run --rm --network host -v "$PWD/loadtest:/scripts" grafana/k6 run /scripts/ledgerline.js
//
// Two back-to-back scenarios:
//   transfers: ledger-only transfers between random wallets (row locks, outbox, idempotency)
//   payments:  full sagas through the payments service, half of them cross-currency over gRPC FX
// Every request carries a fresh Idempotency-Key, as a real client would.

import http from 'k6/http';
import { check } from 'k6';
import { uuidv4 } from 'https://jslib.k6.io/k6-utils/1.4.0/index.js';

const LEDGER = __ENV.LEDGER_URL || 'http://localhost:8081';
const PAYMENTS = __ENV.PAYMENTS_URL || 'http://localhost:8083';
const WALLETS = 200;
const JSON_HEADERS = { 'Content-Type': 'application/json', 'X-Client-Id': 'k6' };

export const options = {
  scenarios: {
    transfers: {
      executor: 'constant-vus', vus: 32, duration: '45s', exec: 'transfer', tags: { flow: 'transfer' },
    },
    payments: {
      executor: 'constant-vus', vus: 32, duration: '45s', startTime: '50s', exec: 'payment', tags: { flow: 'payment' },
    },
  },
  thresholds: {
    'checks{flow:transfer}': ['rate>0.99'],
    'checks{flow:payment}': ['rate>0.99'],
    'http_req_failed{flow:transfer}': ['rate<0.01'],
    'http_req_failed{flow:payment}': ['rate<0.01'],
    // Listed so k6 reports latency per flow; the bounds are loose sanity limits for a shared CI runner.
    'http_req_duration{flow:transfer}': ['p(99)<3000'],
    'http_req_duration{flow:payment}': ['p(99)<5000'],
    // k6 only exports tagged submetrics named in a threshold; these give bench_report.py per-flow counts and rates.
    'http_reqs{flow:transfer}': ['count>0'],
    'http_reqs{flow:payment}': ['count>0'],
  },
  summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

function post(url, body, key) {
  return http.post(url, JSON.stringify(body), { headers: Object.assign({ 'Idempotency-Key': key }, JSON_HEADERS) });
}

function openWallet(currency, kind, policy) {
  const res = post(`${LEDGER}/v1/accounts`, { ownerRef: `k6-${uuidv4()}`, currency, kind, policy }, uuidv4());
  return res.json('id');
}

export function setup() {
  const wallets = { USD: [], EUR: [] };
  for (const c of ['USD', 'EUR']) {
    const inflow = openWallet(c, 'ASSET', 'UNBOUNDED');
    for (let i = 0; i < WALLETS / 2; i++) {
      const w = openWallet(c, 'LIABILITY', 'NON_NEGATIVE');
      post(`${LEDGER}/v1/transfers`, { from: inflow, to: w, amount: { value: '100000.00', currency: c } }, uuidv4());
      wallets[c].push(w);
    }
  }
  return wallets;
}

function pick(list) {
  return list[Math.floor(Math.random() * list.length)];
}

export function transfer(wallets) {
  const c = Math.random() < 0.5 ? 'USD' : 'EUR';
  const from = pick(wallets[c]);
  let to = pick(wallets[c]);
  while (to === from) to = pick(wallets[c]);
  const cents = 1 + Math.floor(Math.random() * 5000);
  const res = post(`${LEDGER}/v1/transfers`,
    { from, to, amount: { value: (cents / 100).toFixed(2), currency: c }, description: 'k6' }, uuidv4());
  check(res, { 'transfer posted': (r) => r.status === 201 }, { flow: 'transfer' });
}

export function payment(wallets) {
  const src = Math.random() < 0.5 ? 'USD' : 'EUR';
  const dst = Math.random() < 0.5 ? 'USD' : 'EUR';
  const payer = pick(wallets[src]);
  let payee = pick(wallets[dst]);
  while (payee === payer) payee = pick(wallets[dst]);
  const cents = 100 + Math.floor(Math.random() * 5000);
  const res = post(`${PAYMENTS}/v1/payments`,
    { payer, payee, amount: { value: (cents / 100).toFixed(2), currency: src }, targetCurrency: dst }, uuidv4());
  check(res, { 'payment completed': (r) => r.status === 201 && r.json('state') === 'COMPLETED' }, { flow: 'payment' });
}
