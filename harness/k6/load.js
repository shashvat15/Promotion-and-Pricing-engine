// 200 quotes/s of 30-line carts against 500 active rules: 60 s warm-up, then 5 min measured (env RATE, WARMUP, MEASURE).
// Run: docker run --rm --network promo_default -v <repo>/harness/k6:/scripts grafana/k6:0.54.0 run /scripts/load.js
import http from 'k6/http';
import { check } from 'k6';
import { cart, rng, ruleSet } from './lib/data.js';
import { BASE, JSON_HEADERS, publishAndWait } from './lib/api.js';

const RATE = Number(__ENV.RATE || 200);
const MEASURE = __ENV.MEASURE || '5m';
const WARMUP = __ENV.WARMUP || '60s';

export const options = {
  scenarios: {
    warmup: { executor: 'constant-arrival-rate', rate: RATE, timeUnit: '1s', duration: WARMUP,
              preAllocatedVUs: 50, maxVUs: 400, tags: { phase: 'warmup' } },
    measure: { executor: 'constant-arrival-rate', rate: RATE, timeUnit: '1s', duration: MEASURE, startTime: WARMUP,
               preAllocatedVUs: 50, maxVUs: 400, tags: { phase: 'measure' } },
  },
  thresholds: {
    'http_req_duration{phase:measure}': ['p(95)<50'],
    'http_req_failed{phase:measure}': ['rate<0.001'],
  },
  summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const version = publishAndWait(ruleSet('LOAD'), cart(rng(1)));
  return { version };
}

export default function (data) {
  const body = cart(rng(__VU * 1000003 + __ITER));
  const res = http.post(`${BASE}/quotes`, JSON.stringify(body), { headers: JSON_HEADERS });
  check(res, {
    'status 200': (r) => r.status === 200,
    'priced with the load version': (r) => r.status === 200 && r.json('version') === data.version,
  });
}

export function handleSummary(summary) {
  return { '/scripts/results/load-summary.json': JSON.stringify(summary, null, 2), stdout: textSummary(summary) };
}

function textSummary(s) {
  const d = s.metrics['http_req_duration{phase:measure}'].values;
  const failed = s.metrics['http_req_failed{phase:measure}'].values.rate;
  const reqs = s.metrics.http_reqs.values;
  return `\nPOST /quotes, measured phase (30-line carts, 500 rules, ${RATE} rps target)\n`
    + `  requests: ${reqs.count} total (${reqs.rate.toFixed(1)}/s over the whole run incl. warm-up)\n`
    + `  latency ms: avg ${d.avg.toFixed(1)}  p50 ${d.med.toFixed(1)}  p90 ${d['p(90)'].toFixed(1)}  `
    + `p95 ${d['p(95)'].toFixed(1)}  p99 ${d['p(99)'].toFixed(1)}  max ${d.max.toFixed(1)}\n`
    + `  failed: ${(failed * 100).toFixed(3)}%\n`
    + `  checks: ${JSON.stringify(Object.fromEntries(s.root_group.checks.map((c) => [c.name, `${c.passes}/${c.passes + c.fails}`])))}\n`;
}
