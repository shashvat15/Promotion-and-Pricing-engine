// One customer, one once-per-30-days offer, 200 redemptions spread over ~12 s while ChaosRun kills a
// replica (SIGKILL) and restarts it. A failed call is retried with the SAME Idempotency-Key, as a real
// till would, so a kill can never create a second redemption or a second winner.
// Run by harness/checker ChaosRun (it does the kill); can also run alone.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter } from 'k6/metrics';
import { BASE, JSON_HEADERS, publishAndWait } from './lib/api.js';

const VUS = Number(__ENV.VUS || 200);
const SPREAD_SECONDS = Number(__ENV.SPREAD || 12);
const OFFER = 'C-LIM-40';

const won = new Counter('offer_won');
const lost = new Counter('offer_lost');
const confirmed = new Counter('confirmed');
const retries = new Counter('retries_after_failure');

export const options = {
  scenarios: { redeem: { executor: 'per-vu-iterations', vus: VUS, iterations: 1, maxDuration: '180s' } },
  thresholds: {
    offer_won: ['count==1'],
    offer_lost: [`count==${VUS - 1}`],
    confirmed: [`count==${VUS}`],
  },
};

const RULES = {
  rules: [
    { id: OFFER, limitKey: 'chaos-shirt-40', priority: 0, level: 'ITEM', scope: { categories: ['shirts'] },
      benefit: { type: 'PERCENT_OFF', basisPoints: 4000 }, limit: { type: 'ONCE_PER_CUSTOMER_PER_DAYS', days: 30 } },
    { id: 'C-UNL-10', priority: 0, level: 'ITEM', scope: { categories: ['shirts'] },
      benefit: { type: 'PERCENT_OFF', basisPoints: 1000 } },
  ],
};

const cartFor = (customerId) => ({ customerId, branchId: 'branch-9', currency: 'INR',
  lines: [{ sku: 'shirt', category: 'shirts', unitPriceMinor: 2000, quantity: 2 }] });

export function setup() {
  publishAndWait(RULES, cartFor('probe'));
  const customer = `chaos-${Date.now()}`;
  const q = http.post(`${BASE}/quotes`, JSON.stringify(cartFor(customer)), { headers: JSON_HEADERS });
  if (q.status !== 200 || !q.json('trace.applied').some((a) => a.rule === OFFER)) {
    throw new Error(`the quote must show the offer: ${q.body}`);
  }
  return { customer, quoteId: q.json('quoteId') };
}

/** Retries until `ok` or 60 attempts; a killed replica answers 502 or drops the connection (status 0). */
function withRetry(call, ok) {
  for (let attempt = 0; attempt < 60; attempt++) {
    const res = call();
    if (ok(res)) return res;
    retries.add(1);
    sleep(0.5);
  }
  return null;
}

export default function (data) {
  sleep(Math.random() * SPREAD_SECONDS);   // spread the burst so the kill lands while requests are in flight
  const key = `${data.customer}-${__VU}`;
  const r = withRetry(() => http.post(`${BASE}/redemptions`, JSON.stringify({ quoteId: data.quoteId }),
    { headers: { ...JSON_HEADERS, 'Idempotency-Key': key } }), (res) => res.status === 201);
  if (!check(r, { 'redemption eventually 201': (res) => res !== null })) return;
  if (r.json('trace.applied').some((a) => a.rule === OFFER)) won.add(1); else lost.add(1);

  const c = withRetry(() => http.post(`${BASE}/redemptions/${r.json('redemptionId')}/confirm`, null),
    (res) => res.status === 200);
  if (check(c, { 'confirm eventually 200': (res) => res !== null }) && c.json('status') === 'CONFIRMED') confirmed.add(1);
}

export function handleSummary(s) {
  const n = (m) => (s.metrics[m] ? s.metrics[m].values.count : 0);
  const ok = Object.values(s.metrics).filter((m) => m.thresholds)
    .every((m) => Object.values(m.thresholds).every((t) => t.ok));
  return { stdout: `\n${VUS} redemptions of one once-per-30-days offer while a replica is killed and restarted:\n`
    + `  offer won: ${n('offer_won')} (must be 1)   lost: ${n('offer_lost')}   confirmed: ${n('confirmed')}\n`
    + `  calls retried after a failure (same Idempotency-Key): ${n('retries_after_failure')}\n`
    + `  thresholds: ${ok ? 'all passed' : 'FAILED'}\n` };
}
