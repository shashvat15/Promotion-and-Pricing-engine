// 200 concurrent redemptions of one once-per-30-days offer by one customer, through nginx to both
// replicas, then 200 concurrent confirms. Exactly one redemption may get the offer.
// Run: docker run --rm --network promo_default -v <repo>/harness/k6:/scripts grafana/k6:0.54.0 run /scripts/redemptions.js
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import { BASE, JSON_HEADERS, publishAndWait } from './lib/api.js';

const VUS = Number(__ENV.VUS || 200);
const OFFER = 'H-LIM-40';

const won = new Counter('offer_won');
const lost = new Counter('offer_lost');
const confirmed = new Counter('confirmed');

export const options = {
  scenarios: { redeem: { executor: 'per-vu-iterations', vus: VUS, iterations: 1, maxDuration: '120s' } },
  thresholds: {
    offer_won: ['count==1'],
    offer_lost: [`count==${VUS - 1}`],
    confirmed: [`count==${VUS}`],
    checks: ['rate==1'],
  },
};

const RULES = {
  rules: [
    { id: OFFER, limitKey: 'harness-shirt-40', priority: 0, level: 'ITEM', scope: { categories: ['shirts'] },
      benefit: { type: 'PERCENT_OFF', basisPoints: 4000 }, limit: { type: 'ONCE_PER_CUSTOMER_PER_DAYS', days: 30 } },
    { id: 'H-UNL-10', priority: 0, level: 'ITEM', scope: { categories: ['shirts'] },
      benefit: { type: 'PERCENT_OFF', basisPoints: 1000 } },
  ],
};

const cartFor = (customerId) => ({ customerId, branchId: 'branch-4', currency: 'INR',
  lines: [{ sku: 'shirt', category: 'shirts', unitPriceMinor: 2000, quantity: 2 }] });

export function setup() {
  publishAndWait(RULES, cartFor('probe'));
  const customer = `harness-${Date.now()}`;
  const q = http.post(`${BASE}/quotes`, JSON.stringify(cartFor(customer)), { headers: JSON_HEADERS });
  if (q.status !== 200 || !q.json('trace.applied').some((a) => a.rule === OFFER)) {
    throw new Error(`the quote must show the offer: ${q.body}`);
  }
  return { customer, quoteId: q.json('quoteId') };
}

export default function (data) {
  const r = http.post(`${BASE}/redemptions`, JSON.stringify({ quoteId: data.quoteId }), {
    headers: { ...JSON_HEADERS, 'Idempotency-Key': `${data.customer}-${__VU}` } });
  check(r, { 'redemption 201': (res) => res.status === 201 });
  if (r.status !== 201) return;
  if (r.json('trace.applied').some((a) => a.rule === OFFER)) won.add(1); else lost.add(1);

  const c = http.post(`${BASE}/redemptions/${r.json('redemptionId')}/confirm`, null);
  check(c, { 'confirm 200': (res) => res.status === 200 });
  if (c.status === 200 && c.json('status') === 'CONFIRMED') confirmed.add(1);
}

export function handleSummary(s) {
  const n = (m) => (s.metrics[m] ? s.metrics[m].values.count : 0);
  return { stdout: `\n${VUS} concurrent redemptions of one once-per-30-days offer by one customer:\n`
    + `  offer won: ${n('offer_won')} (must be 1)   lost: ${n('offer_lost')}   confirmed: ${n('confirmed')}\n`
    + `  thresholds: ${Object.entries(s.metrics).filter(([, m]) => m.thresholds)
        .every(([, m]) => Object.values(m.thresholds).every((t) => t.ok)) ? 'all passed' : 'FAILED'}\n` };
}
