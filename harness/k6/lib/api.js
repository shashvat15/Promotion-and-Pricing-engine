import http from 'k6/http';
import { sleep } from 'k6';

export const BASE = __ENV.BASE || 'http://nginx';
export const JSON_HEADERS = { 'Content-Type': 'application/json' };

/** Creates and publishes a rule set, then waits until quotes are priced with it. Returns its version. */
export function publishAndWait(ruleSet, probeCart) {
  const created = http.post(`${BASE}/rule-sets`, JSON.stringify(ruleSet), { headers: JSON_HEADERS });
  if (created.status !== 201) throw new Error(`rule set rejected: ${created.status} ${created.body}`);
  const version = created.json('version');
  const published = http.post(`${BASE}/rule-sets/${version}/publish`, null);
  if (published.status !== 200) throw new Error(`publish failed: ${published.status} ${published.body}`);
  for (let i = 0; i < 50; i++) {
    const q = http.post(`${BASE}/quotes`, JSON.stringify(probeCart), { headers: JSON_HEADERS });
    if (q.status === 200 && q.json('version') === version) return version;
    sleep(0.2);
  }
  throw new Error(`version ${version} never took effect`);
}
