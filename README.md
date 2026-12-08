# Promotion & Pricing Engine (Aptos P3)

Prices any cart at the **lowest valid total** under stacked promotions, explains every rule it
applied or rejected, reproduces any past quote exactly, and enforces once-per-30-days customer
limits even when two branches redeem in the same second.

- **Design:** [docs/DESIGN.md](docs/DESIGN.md), which describes what is built.
- **Every decision and deviation:** [docs/DECISIONS.md](docs/DECISIONS.md) (D1–D60).
- **Harness details:** [harness/README.md](harness/README.md).

---

## Evaluate it in about 15 minutes

**You need:**
- **Docker** with Compose v2, running. Ports 80, 5432 and 9090 must be free.
- **JDK 21**, with `JAVA_HOME` set. It is needed only for step 3 (tests) and step 5 (checker).
  k6 runs inside Docker, so nothing else needs installing.

Every step has a **bash** version (macOS, Linux, Git Bash) and a **PowerShell** version (Windows).
Run everything from the repository root.

### Step 1: start the stack (first build ≈ 3–5 min)

```sh
docker compose up --build -d     # postgres, 2 app replicas, nginx on :80, prometheus on :9090
docker compose ps                # wait until app1 and app2 show "(healthy)"
```

Check it is ready:

| bash | PowerShell |
|---|---|
| `curl localhost/actuator/health/readiness` | `Invoke-RestMethod http://localhost/actuator/health/readiness` |

✅ Expect `{"status":"UP"}`. A replica reports ready only once its database is reachable and its rule
sets are compiled.

### Step 2: the problem's worked example, by hand

2 shirts at ₹20 plus a cap at ₹10. Rule X: buy 2 shirts, get the cap free. Rule Y: 40% off shirts.
Greedy takes X and charges 4000. The right answer is 3400.

**bash:**

```sh
curl -X POST localhost/rule-sets -H 'Content-Type: application/json' -d '{"rules": [
  {"id": "X", "priority": 0, "level": "ITEM", "benefit": {"type": "BUY_X_GET_Y",
     "buy": {"scope": {"skus": ["shirt"]}, "count": 2}, "get": {"scope": {"skus": ["cap"]}, "count": 1}}},
  {"id": "Y", "priority": 0, "level": "ITEM", "scope": {"categories": ["shirts"]},
   "benefit": {"type": "PERCENT_OFF", "basisPoints": 4000}}]}'
# → {"version":1}  (use the number you get below)
curl -X POST localhost/rule-sets/1/publish        # takes effect 2 s later, on every replica at once
sleep 3
curl -X POST localhost/quotes -H 'Content-Type: application/json' -d '{"customerId": "me",
  "branchId": "b1", "currency": "INR", "lines": [
  {"sku": "shirt", "category": "shirts", "unitPriceMinor": 2000, "quantity": 2},
  {"sku": "cap", "category": "hats", "unitPriceMinor": 1000, "quantity": 1}]}'
# copy the quoteId from the response, then:
curl localhost/quotes/<quoteId>/replay
curl -X POST localhost/redemptions -H 'Content-Type: application/json' -H 'Idempotency-Key: my-order-1' \
     -d '{"quoteId": "<quoteId>"}'
curl -X POST localhost/redemptions/<redemptionId>/confirm
```

**PowerShell** (paste each block whole; the closing `'@` must start its line):

```powershell
$rules = @'
{"rules": [
  {"id": "X", "priority": 0, "level": "ITEM", "benefit": {"type": "BUY_X_GET_Y",
     "buy": {"scope": {"skus": ["shirt"]}, "count": 2}, "get": {"scope": {"skus": ["cap"]}, "count": 1}}},
  {"id": "Y", "priority": 0, "level": "ITEM", "scope": {"categories": ["shirts"]},
   "benefit": {"type": "PERCENT_OFF", "basisPoints": 4000}}]}
'@
$created = Invoke-RestMethod -Method Post -Uri http://localhost/rule-sets -ContentType 'application/json' -Body $rules
Invoke-RestMethod -Method Post -Uri "http://localhost/rule-sets/$($created.version)/publish"
Start-Sleep 3
```

```powershell
$cart = @'
{"customerId": "me", "branchId": "b1", "currency": "INR", "lines": [
  {"sku": "shirt", "category": "shirts", "unitPriceMinor": 2000, "quantity": 2},
  {"sku": "cap", "category": "hats", "unitPriceMinor": 1000, "quantity": 1}]}
'@
$q = Invoke-RestMethod -Method Post -Uri http://localhost/quotes -ContentType 'application/json' -Body $cart
$q.totalMinor
$q.trace | ConvertTo-Json -Depth 5
Invoke-RestMethod "http://localhost/quotes/$($q.quoteId)/replay" | Select-Object match, originalHash, replayedHash
$r = Invoke-RestMethod -Method Post -Uri http://localhost/redemptions -ContentType 'application/json' `
     -Headers @{ 'Idempotency-Key' = 'my-order-1' } -Body "{`"quoteId`": `"$($q.quoteId)`"}"
$r.status
Invoke-RestMethod -Method Post -Uri "http://localhost/redemptions/$($r.redemptionId)/confirm"
```

✅ **Expect:**

| What | Result |
|---|---|
| Quote | `totalMinor` **3400**. The trace shows `Y` applied to `shirt#1, shirt#2` (saving 1600), `X` rejected `WORSE_TOTAL`, and `searchTruncated: false` |
| Replay | `match: true` with two identical hashes |
| Redeem | `PENDING_PAYMENT` and a `reservedUntil` 10 minutes ahead |
| Confirm | `CONFIRMED` |
| Same `Idempotency-Key` again | the identical `redemptionId`, not a second redemption |
| Each response | carries an `X-Upstream` header that alternates between the two replicas |

### Step 2b: "what would last week's orders have cost under this draft?" (Level 3)

This creates a draft with 50% off shirts, **without publishing it**, and simulates the orders confirmed
in the last 7 days: the one you confirmed in step 2.

| bash | PowerShell |
|---|---|
| `curl -X POST localhost/rule-sets -H 'Content-Type: application/json' -d '{"rules": [{"id": "Y50", "priority": 0, "level": "ITEM", "scope": {"categories": ["shirts"]}, "benefit": {"type": "PERCENT_OFF", "basisPoints": 5000}}]}'` | `$draft = Invoke-RestMethod -Method Post -Uri http://localhost/rule-sets -ContentType 'application/json' -Body '{"rules": [{"id": "Y50", "priority": 0, "level": "ITEM", "scope": {"categories": ["shirts"]}, "benefit": {"type": "PERCENT_OFF", "basisPoints": 5000}}]}'` |
| `curl -X POST localhost/simulations -H 'Content-Type: application/json' -d '{"version": 2}'` (use the version you got) | `Invoke-RestMethod -Method Post -Uri http://localhost/simulations -ContentType 'application/json' -Body "{`"version`": $($draft.version)}"` |

✅ **Expect** `orders: 1`, `actualTotalMinor: 3400`, `simulatedTotalMinor: 3000`,
`differenceMinor: -400`, `cheaper: 1`, with that order listed under `largestChanges`.

The simulation is read-only: quote the same cart again and it still costs **3400**, because the draft
was never published.

### Step 3: the test suite (≈ 1 min, needs Docker)

| bash | PowerShell |
|---|---|
| `cd app && ./mvnw test && cd ..` | `cd app; .\mvnw.cmd test; cd ..` |

✅ **Expect** `Tests run: 156, Failures: 0, Errors: 0, Skipped: 0` and `BUILD SUCCESS`.

A red `ERROR … simulated crash` stack trace in the middle is **deliberate**. `RedemptionCrashTest`
crashes a redemption after its claim is made, then proves nothing was left behind.

### Step 4: the harness against the running stack

First set where the scripts are. This is the only line that differs between shells:

| bash (macOS / Linux) | Git Bash (Windows) | PowerShell |
|---|---|---|
| `K6="$PWD/harness/k6"` | `export MSYS_NO_PATHCONV=1; K6="$(pwd -W)/harness/k6"` | `$K6 = "${PWD}\harness\k6"` |

Then run each script. Use `$K6` as shown in bash; PowerShell accepts the same line.

```sh
# 200 people redeem one once-per-30-days offer at the same instant, through nginx to both replicas (≈ 30 s)
docker run --rm --network promo_default -v "${K6}:/scripts" grafana/k6:0.54.0 run --quiet /scripts/redemptions.js

# a new 500-rule version is published in the middle of 200 quotes/s (≈ 1 min)
docker run --rm --network promo_default -v "${K6}:/scripts" grafana/k6:0.54.0 run --quiet /scripts/midload.js

# 50 orders at once for one customer whose price includes a first-visit-of-the-month discount (≈ 10 s)
docker run --rm --network promo_default -v "${K6}:/scripts" grafana/k6:0.54.0 run --quiet /scripts/nth-visits.js

# the latency target: 200 quotes/s, 30-line carts, 500 rules, 60 s warm-up + 5 min measured (≈ 6.5 min, optional)
docker run --rm --network promo_default -v "${K6}:/scripts" grafana/k6:0.54.0 run --quiet /scripts/load.js
```

✅ **Expect:**

| Script | Result |
|---|---|
| `redemptions.js` | `offer won: 1 (must be 1)  lost: 199  confirmed: 200`, then `thresholds: all passed` |
| `midload.js` | `quotes mixing two versions: 0`, about 1,200 old quotes replayed with `0 mismatched`, then `thresholds: all passed` |
| `nth-visits.js` | `first-visit discount given: 1 (must be 1)`, `confirmed: 50`, then `thresholds: all passed` |
| `load.js` | p95 ≈ 13 ms, p99 ≈ 47–49 ms, `failed: 0.000%` |

### Step 5: check every invariant over everything stored so far (≈ 30 s)

| bash | PowerShell |
|---|---|
| `app/mvnw -q -f harness/checker/pom.xml compile exec:java` | `.\app\mvnw.cmd -q -f harness\checker\pom.xml compile exec:java` |

✅ **Expect** nine lines starting `PASS`, then `ALL PASS: 9 of 9 invariants hold`.

The money and version invariants are checked over **every** stored quote, not a sample. An invariant
with nothing to check reports FAIL ("not proven"), never a vacuous pass.

### Step 5b (optional): chaos — kill a replica mid-run (≈ 4 min)

`ChaosRun` sends SIGKILL (like `kill -9`) to replica `app1` during 200 concurrent redemptions and
during 200 quotes/s, restarts it, and then runs every invariant.

| bash | PowerShell |
|---|---|
| `app/mvnw -q -f harness/checker/pom.xml compile exec:java -Dexec.mainClass=com.aptos.promo.checker.ChaosRun` | `.\app\mvnw.cmd -q -f harness\checker\pom.xml compile exec:java "-Dexec.mainClass=com.aptos.promo.checker.ChaosRun"` |

✅ **Expect** the following, then `ALL PASS: 9 of 9 invariants hold`:

- **Scenario 1:** `offer won: 1 (must be 1)`, with all 200 confirmed. A few calls are retried with
  the same Idempotency-Key, and none creates a second redemption.
- **Scenario 2:** about 0.03% of quotes fail. Those are the requests in flight on the killed
  replica. The max latency is about 1 s, as nginx fails over within its 1 s connect timeout.
- **Scenario 3:** 50 concurrent first visits by one customer: exactly 1 gets the first-visit
  discount (no kill).

### Step 6: look around, then stop

- **Prometheus** at http://localhost:9090. Try `pricing_search_truncated_total` or
  `histogram_quantile(0.95, sum by (le) (rate(http_server_requests_seconds_bucket{uri="/quotes"}[5m])))`.
- **The database:** `docker compose exec postgres psql -U promo -d promo`, then for example
  `SELECT version_id, total_minor, trace FROM quote LIMIT 3;`.
- **Stop and wipe:** `docker compose down -v`.

### Troubleshooting

| Symptom | Fix |
|---|---|
| PowerShell: `Cannot bind parameter 'Headers'` | In Windows PowerShell `curl` is `Invoke-WebRequest`. Use the PowerShell commands above, or `curl.exe` |
| `JAVA_HOME is not defined correctly`, or `java` not found | Set `JAVA_HOME` to a JDK 21. A terminal opened inside an app (e.g. VS Code) that was started before `JAVA_HOME` was set will not see it until that app is restarted |
| k6: `network promo_default not found` | The stack is not up: run step 1 |
| k6 on Git Bash: script not found | Use the Git Bash line in step 4 (`MSYS_NO_PATHCONV=1` and `pwd -W`) |
| Port 80 already in use | Stop the other web server (often IIS), or change `"80:80"` in `docker-compose.yml` and use that port |
| Tests: `client version 1.32 is too old` | Already handled: `app/src/test/resources/docker-java.properties` pins Docker API 1.44 (D42) |

---

## API reference

| Endpoint | Body → response |
|---|---|
| `POST /rule-sets` | rule-set JSON → `201 {version}` (a draft). Rule format: [DESIGN.md, Rule JSON](docs/DESIGN.md#rule-json) |
| `POST /rule-sets/{version}/publish` | → `{version, effectiveAt}`. In force on every replica from `effectiveAt` (DB time + 2 s) |
| `POST /quotes` | `{customerId, branchId, currency, lines:[{sku, category, unitPriceMinor, quantity}]}` → `{quoteId, version, grossMinor, discountMinor, totalMinor, lines:[…], trace}` |
| `GET /quotes/{id}/replay` | → `{original, replayed, originalHash, replayedHash, match}` |
| `POST /redemptions` (header `Idempotency-Key`) | `{quoteId}` → `201 {redemptionId, status: "PENDING_PAYMENT", totalMinor, trace, reservedUntil}` |
| `POST /redemptions/{id}/confirm` | → `{status: "CONFIRMED"}` or `409 RESERVATION_EXPIRED` |
| `POST /simulations` | `{version, from?, to?}` → what the confirmed orders in the window (default: the last 7 days) would have cost under `version`, which may be an unpublished draft: `{orders, actualTotalMinor, simulatedTotalMinor, differenceMinor, cheaper, dearer, unchanged, largestChanges:[…]}`. Read-only (Level 3, D62) |

Money is always integer minor units (paise); percentages are basis points.

| Status | Code | When |
|---|---|---|
| 422 | `INVALID_RULE_SET` | Rule set fails parsing or validation; **every** error is listed with its path, and nothing is stored |
| 422 | `INVALID_REQUEST` | Cart is invalid (missing fields, duplicate SKU, quantity < 1, > 100 lines, …) |
| 400 | `MALFORMED_REQUEST` | Body is not the expected JSON (e.g. a fractional price); a missing `Idempotency-Key` |
| 404 | `NOT_FOUND` | Unknown quote, rule-set version or redemption |
| 409 | `ALREADY_PUBLISHED` · `IDEMPOTENCY_KEY_REUSED` · `RESERVATION_EXPIRED` · `QUOTE_NOT_REPRODUCIBLE` · `VISIT_SLOT_TAKEN` | See D41, D48, D49, D51, D65 |
| 503 | `DATABASE_UNAVAILABLE` | No in-memory fallback: without the database, quotes cannot be stored and limits cannot be protected |
| 500 | `INVARIANT_VIOLATION` | The invariant guard refused a price that does not add up (a bug; counted in a metric) |

## What the tests cover

| Layer | What it tries to break |
|---|---|
| Unit + jqwik properties | Exact money (333/333/334, line discounts always sum to the total, the order stage never lowers the total as net rises); branch-and-bound returns the **identical winner** as a brute-force oracle on 3,000 random carts and is never worse than greedy; same cart → same bytes |
| Golden pack ([harness/golden](harness/golden/README.md)) | 40 hand-computed carts. Each is checked against the engine, the brute-force optimum and, for the 9 traps, greedy's worse answer. All must complete without truncation |
| Architecture (ArchUnit) | `pricing.*` must stay pure: no Spring, JDBC, I/O, clock, `now()`, randomness or hash-ordered collections |
| Integration (Postgres 16 in Docker) | 200 concurrent redemptions → exactly 1 winner; a crash mid-transaction leaves nothing; idempotency under 20 concurrent duplicates; a mid-load publish never mixes versions; the exact `effective_at` boundary; single-flight compile on a stale replica; replay after a publish; a 422 changes nothing |
| Harness (steps 4–5b) | The same guarantees against the real 2-replica deployment through nginx, including a replica killed with SIGKILL mid-run |

## Performance (measured)

200 quotes/s of 30-line carts against 500 active rules, 2 replicas behind nginx, everything on one
laptop (Docker VM: 16 CPUs, 7.9 GB), 60 s warm-up then 5 min measured. Across repeated runs:
**p95 12.8 ms, p99 47.6–48.6 ms, 0 failed requests** at the chosen node budget of 250,000.

The max (≈ 0.6 s) is a single tail outlier from a search that ran to its full budget. A search is
cut off by node count, never by time, so the same cart always gets the same answer.

## Known limits

- **Search truncation (D56–D58).** The best-price search stops after 250,000 nodes per quote, so
  latency stays bounded. A truncated answer is **always at least as good as greedy** and is flagged
  `searchTruncated: true` in the trace. On the deliberately dense generated rule set (40% of item
  rules in 40 overlapping exclusivity groups):

  | Node budget | p95 | p99 | Truncated | Not optimal (mean / worst gap) |
  |---|---|---|---|---|
  | 50,000 | 11.3 ms | 24.6 ms | 3.21% | 1.40% (₹100 / ₹724) |
  | **250,000 (chosen)** | 12.8 ms | 47.6 ms | 1.17% | **0.43% (₹92 / ₹691)** |
  | 1,000,000 | 13.2 ms | 82.6 ms ✗ | 0.42% | 0.13% (₹76 / ₹454) |

  250,000 is the largest budget with p99 under 50 ms. The margin is thin (1–2 ms), and the budget
  is configurable (`PRICING_NODE_BUDGET`). Every quote stores its budget, so replay is unaffected
  by a change. The cause is the number of exclusivity-group combinations; the fix is listed below.
- **Spend threshold on gross (design assumption).** An order threshold is tested on the gross
  subtotal, before item discounts, while the discount is taken from the net. A customer can meet a
  threshold with items that are then discounted below it. This keeps the item search and the order
  stage independent and exact (D9).
- **Replay after an engine change.** A quote replays under its own rule-set version, context, time
  and node budget, but with today's engine code. If a code change alters a price, replay shows
  `match: false` with both `engineVersion`s visible (D40), and redeeming that quote is refused with
  `QUOTE_NOT_REPRODUCIBLE` rather than charging a price the customer never saw (D51).
- **A replica crash fails its in-flight requests (D61).** When a replica is killed, the requests it
  is serving at that moment fail: about 0.03% of quotes in the chaos run. nginx does not resend
  non-idempotent POSTs. Clients retry: a redemption retried with the same Idempotency-Key gets the
  original result, or starts clean if the crash rolled it back. New requests fail over to the other
  replica within 1 s. No invariant breaks.
- **Out of scope:** authentication, tax, multi-currency carts and a real payment provider. Latency
  numbers come from one laptop running every service at once.

## What I would do with another week

1. **Lagrangian relaxation of exclusivity constraints.** A group-level bound tight enough to prune
   most group combinations, the measured cause of truncation (D56). The goal is to cut the 0.43%
   of non-optimal answers without raising p99.
2. **A candidate cache per (version, SKU set)** for repeated menus, and net-subtotal thresholds as a
   rule option.
3. **An outbox table** for redemption events, if downstream systems need them.
4. **Asynchronous simulation** for windows beyond 5,000 orders: a job table plus polling, instead
   of one synchronous request.

## Repository layout

```
app/                  the service (Java 21, Spring Boot 3, JdbcTemplate, Flyway)
  pricing/            the pure core: model, compile, solve, money, trace, core
  api/ application/   HTTP, use cases and transactions
  registry/ limits/ persistence/
harness/              drives the system from outside: k6 scripts, invariant checker, golden pack
deploy/               nginx.conf, prometheus.yml
docs/                 DESIGN.md, DECISIONS.md
docker-compose.yml
```
