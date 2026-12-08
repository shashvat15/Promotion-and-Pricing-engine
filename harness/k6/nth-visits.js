// 50 concurrent redemptions of one quote whose price includes a first-visit-of-the-month discount, by one
// customer, through nginx to both replicas. Exactly one may get it (Nth-visit slot claim, D65). The winner
// pays first; the others pay a few seconds later, as later visits.
// Run: docker run --rm --network promo_default -v <repo>/harness/k6:/scripts grafana/k6:0.54.0 run /scripts/nth-visits.js
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter } from 'k6/metrics';
import { BASE, JSON_HEADERS, publishAndWait } from './lib/api.js';

const VUS = Number(__ENV.VUS || 50);
const OFFER = 'N-FIRST-50';

const won = new Counter('first_visit_won');
const lost = new Counter('first_visit_lost');
const confirmed = new Counter('confirmed');

export const options = {
  scenarios: { redeem: { executor: 'per-vu-iterations', vus: VUS, iterations: 1, maxDuration: '120s' } },
  thresholds: {
    first_visit_won: ['count==1'],
    first_visit_lost: [`count==${VUS - 1}`],
    confirmed: [`count==${VUS}`],
  },
};

const RULES = {
  rules: [
    { id: OFFER, priority: 0, level: 'ITEM', scope: { categories: ['shirts'] },
      conditions: [{ type: 'NTH_VISIT_IN_MONTH', n: 1 }], benefit: { type: 'PERCENT_OFF', basisPoints: 5000 } },
    { id: 'N-UNL-10', priority: 0, level: 'ITEM', scope: { categories: ['shirts'] },
      benefit: { type: 'PERCENT_OFF', basisPoints: 1000 } },
  ],
};

const cartFor = (customerId) => ({ customerId, branchId: 'branch-7', currency: 'INR',
  lines: [{ sku: 'shirt', category: 'shirts', unitPriceMinor: 2000, quantity: 2 }] });

export function setup() {
  publishAndWait(RULES, cartFor(`probe-${Date.now()}`));
  const customer = `nth-${Date.now()}`;
  const q = http.post(`${BASE}/quotes`, JSON.stringify(cartFor(customer)), { headers: JSON_HEADERS });
  if (q.status !== 200 || !q.json('trace.applied').some((a) => a.rule === OFFER)) {
    throw new Error(`the quote must show the first-visit offer: ${q.body}`);
  }
  return { customer, quoteId: q.json('quoteId') };
}

export default function (data) {
  const r = http.post(`${BASE}/redemptions`, JSON.stringify({ quoteId: data.quoteId }), {
    headers: { ...JSON_HEADERS, 'Idempotency-Key': `${data.customer}-${__VU}` } });
  if (!check(r, { 'redemption 201': (res) => res.status === 201 })) return;
  const isFirstVisit = r.json('trace.applied').some((a) => a.rule === OFFER);
  if (isFirstVisit) won.add(1); else { lost.add(1); sleep(3); }   // the first visit pays first

  const c = http.post(`${BASE}/redemptions/${r.json('redemptionId')}/confirm`, null);
  if (check(c, { 'confirm 200': (res) => res.status === 200 })) confirmed.add(1);
}

export function handleSummary(s) {
  const n = (m) => (s.metrics[m] ? s.metrics[m].values.count : 0);
  const ok = Object.values(s.metrics).filter((m) => m.thresholds)
    .every((m) => Object.values(m.thresholds).every((t) => t.ok));
  return { stdout: `\n${VUS} concurrent redemptions of a first-visit-of-the-month offer by one customer:\n`
    + `  first-visit discount given: ${n('first_visit_won')} (must be 1)   priced as later visits: ${n('first_visit_lost')}   confirmed: ${n('confirmed')}\n`
    + `  thresholds: ${ok ? 'all passed' : 'FAILED'}\n` };
}
