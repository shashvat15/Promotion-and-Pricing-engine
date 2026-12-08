# Harness

Everything here drives the running system from outside, via its HTTP API (through nginx, so both
replicas) and its database. None of it is application code. Start the stack first:
`docker compose up --build -d`.

| What | How to run (from the repo root) | Proves |
|---|---|---|
| `k6/load.js` | `docker run --rm --network promo_default -v "$PWD/harness/k6:/scripts" grafana/k6:0.54.0 run /scripts/load.js` | 200 quotes/s of 30-line carts against 500 rules, 60 s warm-up + 5 min: p95/p99 per run (env `RATE`, `WARMUP`, `MEASURE`) |
| `k6/redemptions.js` | same, with `/scripts/redemptions.js` | 200 concurrent redemptions of one once-per-30-days offer by one customer across both replicas: exactly 1 wins, all 200 confirm |
| `k6/midload.js` | same, with `/scripts/midload.js` | A new 500-rule version published mid-load at 200 quotes/s: no quote mixes versions, and 200+ old quotes replay to matching hashes after the switch |
| `k6/nth-visits.js` | same, with `/scripts/nth-visits.js` | 50 concurrent redemptions by one customer whose price includes a first-visit-of-the-month discount: exactly 1 gets it, the rest are priced as later visits, all confirm (D65) |
| `checker/` | `app/mvnw -q -f harness/checker/pom.xml compile exec:java` | PASS/FAIL for every invariant in `docs/DETAILED_DESIGN.md` (plus 3b: at most one confirmed Nth visit per customer per month; 4b: versions never interleave in time across replicas, i.e. atomic publish; and per-rule limit windows), over **every** stored quote and redemption (set-based SQL), plus 200 random replays and 1,000 identical quotes through nginx. Exits 1 on any FAIL. An invariant with nothing to check reports FAIL ("not proven") |
| `checker/` ChaosRun | `app/mvnw -q -f harness/checker/pom.xml compile exec:java -Dexec.mainClass=com.aptos.promo.checker.ChaosRun` | Kills replica app1 with SIGKILL during 200 redemptions (`k6/chaos-redemptions.js`) and during 200 quotes/s (`k6/load.js`), restarts it, then runs every invariant. Last run: 1 of 200 won, all confirmed; 0.03% of quotes failed at the kill (in flight); max 1.0 s; 8/8 invariants (D61) |
| `checker/` DistributedRun + `docker-compose.distributed.yml` | stack started with `docker compose -f docker-compose.yml -f harness/docker-compose.distributed.yml up --build -d`, then `app/mvnw -q -f harness/checker/pom.xml compile exec:java -Dexec.mainClass=com.aptos.promo.checker.DistributedRun` | The replicas act like separate machines: clocks 5 h apart (libfaketime: app1 -2 h, app2 +3 h) and app2 reaching Postgres through Toxiproxy (10 ms +/- 5 ms each way). Proves both conditions are live, then runs redemptions, mid-load publish and Nth-visit scenarios and every invariant. A planted bug (version chosen by the JVM clock) makes it fail (D67) |
| `golden/` | `cd app && ./mvnw test -Dtest=GoldenPackTest` | 40 hand-computed carts, 9 greedy traps (see `golden/README.md`) |

`k6/lib/data.js` is the shared, seeded data: a mock menu of 1,000 SKUs in 50 categories, a dense
500-rule set and 30-line carts. On Windows Git Bash, prefix the `docker run` commands with
`MSYS_NO_PATHCONV=1`.

Results from the last full run are in the main README ("Performance") and `docs/DECISIONS.md` (D58–D60).
