// Publishes a new 500-rule version in the middle of 200 quotes/s. Every quote must be priced by one
// version only (rule-id prefix MIDA- or MIDB- matching the version it reports), and at least 200
// quotes of the old version are replayed after the switch and must match.
// Run: docker run --rm --network promo_default -v <repo>/harness/k6:/scripts grafana/k6:0.54.0 run /scripts/midload.js
import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import { cart, rng, ruleSet } from './lib/data.js';
import { BASE, JSON_HEADERS } from './lib/api.js';
import { publishAndWait } from './lib/api.js';

const quotedOld = new Counter('quoted_old_version');
const quotedNew = new Counter('quoted_new_version');
const mixed = new Counter('mixed_version_quotes');
const replayMatch = new Counter('replay_match');
const replayMismatch = new Counter('replay_mismatch');

export const options = {
  scenarios: {
    quotes: { executor: 'constant-arrival-rate', rate: 200, timeUnit: '1s', duration: '50s',
              preAllocatedVUs: 60, maxVUs: 300, exec: 'quote' },
    publisher: { executor: 'per-vu-iterations', vus: 1, iterations: 1, startTime: '20s', exec: 'publishNew' },
  },
  thresholds: {
    mixed_version_quotes: ['count==0'],
    quoted_old_version: ['count>0'],
    quoted_new_version: ['count>0'],
    replay_mismatch: ['count==0'],
    replay_match: ['count>=200'],
    http_req_failed: ['rate==0'],
  },
};

export function setup() {
  return { oldVersion: publishAndWait(ruleSet('MIDA'), cart(rng(1))) };
}

export function publishNew() {
  const created = http.post(`${BASE}/rule-sets`, JSON.stringify(ruleSet('MIDB')), { headers: JSON_HEADERS });
  http.post(`${BASE}/rule-sets/${created.json('version')}/publish`, null);
}

// VU-local: each VU remembers some of its own old-version quotes and replays them after it sees the switch.
const oldQuotes = [];
let sawNewVersion = false;

export function quote(data) {
  const r = http.post(`${BASE}/quotes`, JSON.stringify(cart(rng(__VU * 1000003 + __ITER))), { headers: JSON_HEADERS });
  if (!check(r, { 'quote 200': (res) => res.status === 200 })) return;
  const isOld = r.json('version') === data.oldVersion;
  const prefix = isOld ? 'MIDA-' : 'MIDB-';
  const ids = r.json('trace.applied').map((a) => a.rule).concat(r.json('trace.rejected').map((x) => x.rule));
  if (!ids.every((id) => id.startsWith(prefix))) mixed.add(1);
  if (isOld) {
    quotedOld.add(1);
    if (oldQuotes.length < 20) oldQuotes.push(r.json('quoteId'));
  } else {
    quotedNew.add(1);
    sawNewVersion = true;
  }
  if (sawNewVersion && oldQuotes.length > 0) {
    const replay = http.get(`${BASE}/quotes/${oldQuotes.pop()}/replay`);
    if (replay.status === 200 && replay.json('match') === true && replay.json('replayed.version') === data.oldVersion) {
      replayMatch.add(1);
    } else {
      replayMismatch.add(1);
    }
  }
}

export function handleSummary(s) {
  const n = (m) => (s.metrics[m] ? s.metrics[m].values.count : 0);
  const ok = Object.values(s.metrics).filter((m) => m.thresholds)
    .every((m) => Object.values(m.thresholds).every((t) => t.ok));
  return { stdout: `\nMid-load publish at 200 quotes/s (500 rules per version):\n`
    + `  quotes priced by old version: ${n('quoted_old_version')}   by new version: ${n('quoted_new_version')}\n`
    + `  quotes mixing two versions: ${n('mixed_version_quotes')} (must be 0)\n`
    + `  old quotes replayed after the switch: ${n('replay_match')} matched, ${n('replay_mismatch')} mismatched\n`
    + `  thresholds: ${ok ? 'all passed' : 'FAILED'}\n` };
}
