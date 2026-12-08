# Promotion & Pricing Engine (Aptos P3)

A shop has many promotions at once: "40% off shirts", "buy 2 shirts, get a cap free", "₹500 off
over ₹5,000", "50% off on your first visit this month", "once per customer every 30 days".
Some can be combined, some cannot. This service takes a cart and:

1. **Finds the cheapest valid price.** It tries the combinations, not just the first promotion that
   looks good, so it never picks a worse deal by accident.
2. **Explains the price.** Every response says which promotions were applied, which were not, and why.
3. **Gives the same answer every time.** The same cart always gets the same price, and any past
   quote can be replayed later and gives exactly the same result.
4. **Splits discounts fairly across lines.** If the customer returns one item, the refund is exact to
   the paisa.
5. **Protects one-time offers.** If two branches try to give the same customer a once-per-30-days
   offer in the same second, only one gets it, even when running on two servers.

More detail:
- **Design doc:** [Design_Doc.pdf](Design_Doc.pdf).
- **Detailed design:** [docs/DETAILED_DESIGN.md](docs/DETAILED_DESIGN.md), which matches what is built.
- **Every decision and why:** [docs/DECISIONS.md](docs/DECISIONS.md) (D1–D67).
- **Test harness:** [harness/README.md](harness/README.md).

---

## How it is put together

```
            ┌──────────────┐
 client ──▶ │ nginx  (:80) │ ── round robin ──┬──▶ app1 (Spring Boot) ──┐
            └──────────────┘                  └──▶ app2 (Spring Boot) ──┤
                                                                        ▼
                                  prometheus (:9090)            postgres 16 (:5432)
```

- **Two copies of the app** (replicas) run behind nginx, to prove it works across servers.
- **Postgres** is the single source of truth: rule versions, quotes, redemptions and customer limits.
- **The pricing core** (`app/.../pricing`) is plain Java with no database, clock or randomness in it.
  That is what makes prices repeatable.
- Money is always whole **paise** (`2000` = ₹20). Percentages are **basis points** (`4000` = 40%).

### The main words

| Word | Meaning |
|---|---|
| **Rule set** | A list of promotions in JSON. Each change creates a new numbered **version**. |
| **Publish** | Makes a version live on both replicas at the same moment (2 s after publishing). |
| **Quote** | The priced cart, with a full trace. Saved, so it can be replayed. Valid for 15 minutes. |
| **Redemption** | The customer decides to buy. Limited offers are **reserved** for 10 minutes. |
| **Confirm** | Payment went through. The reservation becomes permanent. |
| **Idempotency-Key** | A unique id the client sends with a redemption. Sending it twice gives the same result, never a second order. |

---

## How to run it 

**You need:**
- **Docker** with Compose v2, running. Ports 80, 5432 and 9090 must be free.
- **JDK 21**, with `JAVA_HOME` set. Only needed for step 3 (tests) and step 5 (checker).
  The load tool k6 runs inside Docker, so nothing else needs installing.

Every step has a **bash** version (macOS, Linux, Git Bash) and a **PowerShell** version (Windows).
Run everything from the repository root (the folder with `docker-compose.yml`).

### Step 1: start everything (first build takes 3–15 min, mostly downloading dependencies; later starts take about 20 s)

```sh
docker compose up --build -d     # postgres, 2 app replicas, nginx on :80, prometheus on :9090
docker compose ps                # wait until app1 and app2 show "(healthy)"
```

Check it is ready:

| bash | PowerShell |
|---|---|
| `curl localhost/actuator/health/readiness` | `Invoke-RestMethod http://localhost/actuator/health/readiness` |

✅ Expect `{"status":"UP"}`. A replica says "ready" only after it can reach the database and has
loaded the rules.

### Step 2: try the example from the problem statement

The cart: 2 shirts at ₹20 each and a cap at ₹10 (₹50 total). Two promotions:
- **X:** buy 2 shirts, get the cap free (saves ₹10).
- **Y:** 40% off shirts (saves ₹16).

They cannot both use the same shirts. A simple "take the first good deal" approach picks X and
charges ₹40. The right answer is Y, which charges **₹34** (`3400` paise).

**bash:**

```sh
curl -X POST localhost/rule-sets -H 'Content-Type: application/json' -d '{"rules": [
  {"id": "X", "priority": 0, "level": "ITEM", "benefit": {"type": "BUY_X_GET_Y",
     "buy": {"scope": {"skus": ["shirt"]}, "count": 2}, "get": {"scope": {"skus": ["cap"]}, "count": 1}}},
  {"id": "Y", "priority": 0, "level": "ITEM", "scope": {"categories": ["shirts"]},
   "benefit": {"type": "PERCENT_OFF", "basisPoints": 4000}}]}'
# → {"version":1}  (use the number you get below)
curl -X POST localhost/rule-sets/1/publish        # goes live 2 s later, on both replicas at once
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

**PowerShell** (paste each block whole; the closing `'@` must be at the start of its line):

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
| Quote | `totalMinor` **3400**. The trace shows `Y` applied to `shirt#1, shirt#2` (saving 1600), `X` rejected with `WORSE_TOTAL`, and `searchTruncated: false` |
| Replay | `match: true`, with two identical hashes |
| Redeem | `PENDING_PAYMENT`, and a `reservedUntil` 10 minutes ahead |
| Confirm | `CONFIRMED` |
| Redeem again with the same `Idempotency-Key` | the same `redemptionId`, not a second order |
| Every response | has an `X-Upstream` header that switches between the two replicas |

### Step 2b: "what would last week's orders have cost under this new draft?" (Level 3)

This creates a draft with 50% off shirts, **without publishing it**, and re-prices the orders
confirmed in the last 7 days (the one from step 2).

| bash | PowerShell |
|---|---|
| `curl -X POST localhost/rule-sets -H 'Content-Type: application/json' -d '{"rules": [{"id": "Y50", "priority": 0, "level": "ITEM", "scope": {"categories": ["shirts"]}, "benefit": {"type": "PERCENT_OFF", "basisPoints": 5000}}]}'` | `$draft = Invoke-RestMethod -Method Post -Uri http://localhost/rule-sets -ContentType 'application/json' -Body '{"rules": [{"id": "Y50", "priority": 0, "level": "ITEM", "scope": {"categories": ["shirts"]}, "benefit": {"type": "PERCENT_OFF", "basisPoints": 5000}}]}'` |
| `curl -X POST localhost/simulations -H 'Content-Type: application/json' -d '{"version": 2}'` (use the version you got) | `Invoke-RestMethod -Method Post -Uri http://localhost/simulations -ContentType 'application/json' -Body "{`"version`": $($draft.version)}"` |

✅ **Expect** `orders: 1`, `actualTotalMinor: 3400`, `simulatedTotalMinor: 3000`,
`differenceMinor: -400`, `cheaper: 1`, with that order listed under `largestChanges`.

A simulation changes nothing. Quote the same cart again and it still costs **3400**, because the
draft was never published.

### Step 3: run the automated tests (about 1 min, needs Docker)

| bash | PowerShell |
|---|---|
| `cd app && ./mvnw test && cd ..` | `cd app; .\mvnw.cmd test; cd ..` |

✅ **Expect** `Tests run: 163, Failures: 0, Errors: 0, Skipped: 0` and `BUILD SUCCESS`.

You will see a red `ERROR … simulated crash` stack trace in the middle. **That is on purpose:**
`RedemptionCrashTest` crashes a redemption half-way and then checks nothing was left behind.

### Step 4: stress the running system

These scripts act like many shops at once, from outside the app. First, tell Docker where the
scripts are. This is the only line that differs between shells:

| bash (macOS / Linux) | Git Bash (Windows) | PowerShell |
|---|---|---|
| `K6="$PWD/harness/k6"` | `export MSYS_NO_PATHCONV=1; K6="$(pwd -W)/harness/k6"` | `$K6 = "${PWD}\harness\k6"` |

Then run each script. The same lines work in bash and PowerShell:

```sh
# 200 people redeem one once-per-30-days offer at the same moment, across both replicas (≈ 30 s)
docker run --rm --network promo_default -v "${K6}:/scripts" grafana/k6:0.54.0 run --quiet /scripts/redemptions.js

# a new 500-rule version is published while 200 quotes/s are running (≈ 1 min)
docker run --rm --network promo_default -v "${K6}:/scripts" grafana/k6:0.54.0 run --quiet /scripts/midload.js

# 50 orders at once from one customer, all hoping for the first-visit-of-the-month discount (≈ 10 s)
docker run --rm --network promo_default -v "${K6}:/scripts" grafana/k6:0.54.0 run --quiet /scripts/nth-visits.js

# the speed target: 200 quotes/s, 30-line carts, 500 rules; 1 min warm-up + 5 min measured (≈ 6.5 min, optional)
docker run --rm --network promo_default -v "${K6}:/scripts" grafana/k6:0.54.0 run --quiet /scripts/load.js
```

✅ **Expect:**

| Script | Result |
|---|---|
| `redemptions.js` | `offer won: 1 (must be 1)  lost: 199  confirmed: 200`, then `thresholds: all passed` |
| `midload.js` | `quotes mixing two versions: 0`, about 1,200 old quotes replayed with `0 mismatched`, then `thresholds: all passed` |
| `nth-visits.js` | `first-visit discount given: 1 (must be 1)`, `confirmed: 50`, then `thresholds: all passed` |
| `load.js` | p95 ≈ 13 ms, p99 ≈ 47–49 ms, `failed: 0.000%` |

### Step 5: check the rules were never broken (about 30 s)

The checker reads the database and checks every promise the system makes (its "invariants"), for
example: line discounts always add up exactly, a limited offer was never used twice, every quote
replays to the same result.

| bash | PowerShell |
|---|---|
| `app/mvnw -q -f harness/checker/pom.xml compile exec:java` | `.\app\mvnw.cmd -q -f harness\checker\pom.xml compile exec:java` |

✅ **Expect** ten lines starting with `PASS`, then `ALL PASS: 10 of 10 invariants hold`.

Money and version checks cover **every** stored quote, not a sample. If a check has nothing to look
at, it reports FAIL ("not proven") rather than passing by default.

### Step 5b (optional): kill a server in the middle of a run (about 4 min)

`ChaosRun` force-kills replica `app1` (like `kill -9`) during 200 simultaneous redemptions and
again during 200 quotes/s, restarts it, then runs all the checks from step 5.

| bash | PowerShell |
|---|---|
| `app/mvnw -q -f harness/checker/pom.xml compile exec:java -Dexec.mainClass=com.aptos.promo.checker.ChaosRun` | `.\app\mvnw.cmd -q -f harness\checker\pom.xml compile exec:java "-Dexec.mainClass=com.aptos.promo.checker.ChaosRun"` |

✅ **Expect** the following, then `ALL PASS: 10 of 10 invariants hold`:

- **Scenario 1:** `offer won: 1 (must be 1)`, and all 200 confirmed. A few calls are retried with
  the same Idempotency-Key; none creates a second order.
- **Scenario 2:** about 0.03% of quotes fail: the requests that were inside the killed server at
  that moment. The slowest request is about 1 s, because nginx switches to the other server after
  a 1 s connect timeout.
- **Scenario 3:** 50 first-visit orders at once from one customer: exactly 1 gets the discount.

### Step 5c (optional): act as if the two servers were separate machines (about 8 min)

On one laptop, both replicas share one clock and a very fast network, so some timing bugs could
hide. This run takes that comfort away:
- **Clocks 5 hours apart:** app1's clock runs 2 h behind and app2's 3 h ahead (using libfaketime).
- **A slower network:** app2 reaches Postgres through Toxiproxy, with 10 ms ± 5 ms delay each way.

It first proves both conditions are really in place: it reads each server's own clock, and checks
that app2's database connections come through Toxiproxy. Then it runs the redemption, mid-load
publish and first-visit scenarios, followed by all the checks from step 5.

**bash:**

```sh
docker compose down -v
docker compose -f docker-compose.yml -f harness/docker-compose.distributed.yml up --build -d
app/mvnw -q -f harness/checker/pom.xml compile exec:java -Dexec.mainClass=com.aptos.promo.checker.DistributedRun
docker compose -f docker-compose.yml -f harness/docker-compose.distributed.yml down -v   # then step 1 for the normal setup
```

**PowerShell:**

```powershell
docker compose down -v
docker compose -f docker-compose.yml -f harness\docker-compose.distributed.yml up --build -d
.\app\mvnw.cmd -q -f harness\checker\pom.xml compile exec:java "-Dexec.mainClass=com.aptos.promo.checker.DistributedRun"
docker compose -f docker-compose.yml -f harness\docker-compose.distributed.yml down -v   # then step 1 for the normal setup
```

✅ **Expect** `clock skew: app1 -2.0 h, app2 +3.0 h`, all three scenarios `all passed`, then
`ALL PASS: 10 of 10 invariants hold`.

**Why this run can be trusted:** I planted a bug that made each server pick the rule version using
its own clock. This run failed (versions overlapped in time, and the two servers priced the same
cart differently), while `midload.js` on its own still passed.

### Step 6: look around, then stop

- **Metrics** in Prometheus at http://localhost:9090. Try `pricing_search_truncated_total`, or
  `histogram_quantile(0.95, sum by (le) (rate(http_server_requests_seconds_bucket{uri="/quotes"}[5m])))`.
- **The database:** `docker compose exec postgres psql -U promo -d promo`, then for example
  `SELECT version_id, total_minor, trace FROM quote LIMIT 3;`.
- **Stop and delete all data:** `docker compose down -v`.

### If something goes wrong

| Problem | Fix |
|---|---|
| PowerShell: `Cannot bind parameter 'Headers'` | In Windows PowerShell, `curl` is really `Invoke-WebRequest`. Use the PowerShell commands above, or type `curl.exe` |
| `JAVA_HOME is not defined correctly`, or `java` not found | Set `JAVA_HOME` to a JDK 21. A terminal inside an app (e.g. VS Code) opened before you set it will not see it until you restart that app |
| k6: `network promo_default not found` | The system is not running: do step 1 |
| k6 on Git Bash: script not found | Use the Git Bash line in step 4 (`MSYS_NO_PATHCONV=1` and `pwd -W`) |
| Port 80 already in use | Stop the other web server (often IIS), or change `"80:80"` in `docker-compose.yml` and use that port |
| Tests: `client version 1.32 is too old` | Already handled: `app/src/test/resources/docker-java.properties` sets Docker API 1.44 (D42) |

---

## Known limits

These are the places where the system knowingly falls short, what that means in practice, and why.

1. **On very crowded rule sets, about 1 in 230 quotes is not the cheapest possible (D56–D58).**
   Finding the best combination can explode when many promotions overlap. To keep every quote fast,
   the search stops after checking 250,000 combinations. When it stops early:
   - the answer is **still at least as good as the simple "first good deal" approach**;
   - the trace says so (`searchTruncated: true`);
   - the same cart still always gets the same answer, because the cut-off counts steps, not time.

   Measured on a deliberately hard test set (40% of rules in 40 overlapping "can't combine" groups):

   | Search limit | p95 | p99 | Stopped early | Not the cheapest (average / worst extra cost) |
   |---|---|---|---|---|
   | 50,000 | 11.3 ms | 24.6 ms | 3.21% | 1.40% (₹100 / ₹724) |
   | **250,000 (chosen)** | 12.8 ms | 47.6 ms | 1.17% | **0.43% (₹92 / ₹691)** |
   | 1,000,000 | 13.2 ms | 82.6 ms ✗ | 0.42% | 0.13% (₹76 / ₹454) |

   250,000 is the largest limit that keeps p99 under 50 ms, with only 1–2 ms to spare. It can be
   changed with `PRICING_NODE_BUDGET`. Each quote stores the limit it used, so old quotes still
   replay exactly.

2. **Spend thresholds look at the price before item discounts (D9).** "₹500 off over ₹5,000" checks
   the cart total *before* item discounts, but the ₹500 comes off the discounted total. So a cart
   can qualify even if item discounts bring it below ₹5,000. This keeps the two pricing stages
   separate and exact.

3. **Changing the pricing code can break replay of old quotes (D40, D51).** A replay uses the
   quote's own rules, customer data, time and search limit, but **today's code**. If a code change
   alters a price, replay shows `match: false` (with both engine versions shown), and redeeming that
   quote is refused with `QUOTE_NOT_REPRODUCIBLE`. The customer is never charged a price they were
   not shown.

4. **When a server crashes, the requests inside it at that moment fail (D61).** About 0.03% of
   quotes failed in the chaos run. nginx does not resend these POST requests, because resending
   could duplicate work. The client should retry: a redemption retried with the same
   Idempotency-Key returns the original result, or starts fresh if the crash undid it. New requests
   go to the other server within 1 s. No check from step 5 ever failed.

5. **Simulation is limited to 5,000 orders per request (D62).** It runs inside one HTTP request.
   Bigger windows are cut at 5,000 and the response says `ordersTruncated: true`.

6. **The database is required.** If Postgres is down, the app answers `503` instead of guessing,
   because without it quotes cannot be saved and one-time offers cannot be protected.

7. **Not built (out of scope):** login/authentication, tax, carts in more than one currency, and a
   real payment provider ("confirm" stands in for payment).

8. **Everything was tested on one laptop.** All speed numbers come from one machine running every
   service at once (Docker VM: 16 CPUs, 7.9 GB). Step 5c imitates separate machines (clocks 5 hours
   apart, a slower network to the database) and every check still passes. It does not cover real
   network failures between machines, such as a server cut off from the database while it is
   still running.

---

## API reference

| Endpoint | Send → get back |
|---|---|
| `POST /rule-sets` | rule-set JSON → `201 {version}` (a draft). Rule format: [DETAILED_DESIGN.md, Rule JSON](docs/DETAILED_DESIGN.md#rule-json) |
| `POST /rule-sets/{version}/publish` | → `{version, effectiveAt}`. Live on every replica from `effectiveAt` (database time + 2 s) |
| `POST /quotes` | `{customerId, branchId, currency, lines:[{sku, category, unitPriceMinor, quantity}]}` → `{quoteId, version, grossMinor, discountMinor, totalMinor, lines:[…], trace}` |
| `GET /quotes/{id}/replay` | → `{original, replayed, originalHash, replayedHash, match}` |
| `POST /redemptions` (header `Idempotency-Key`) | `{quoteId}` → `201 {redemptionId, status: "PENDING_PAYMENT", totalMinor, trace, reservedUntil}` |
| `POST /redemptions/{id}/confirm` | → `{status: "CONFIRMED"}`, or `409` (see below) |
| `POST /simulations` | `{version, from?, to?}` → what the confirmed orders in that window (default: last 7 days) would have cost under `version` (a draft is fine): `{orders, actualTotalMinor, simulatedTotalMinor, differenceMinor, cheaper, dearer, unchanged, largestChanges:[…]}`. Changes nothing |

**Errors:**

| Status | Code | When |
|---|---|---|
| 422 | `INVALID_RULE_SET` | The rule set is wrong. **Every** problem is listed with where it is, and nothing is saved |
| 422 | `INVALID_REQUEST` | The cart is wrong (missing fields, same SKU twice, quantity < 1, more than 100 lines, …) |
| 400 | `MALFORMED_REQUEST` | Not the expected JSON (e.g. a price with decimals), or no `Idempotency-Key` |
| 404 | `NOT_FOUND` | Unknown quote, version or redemption |
| 409 | `ALREADY_PUBLISHED` | That version is already published |
| 409 | `IDEMPOTENCY_KEY_REUSED` | The same key was already used for a different quote |
| 409 | `RESERVATION_EXPIRED` | More than 10 minutes passed before confirm; redeem again for a fresh price |
| 409 | `QUOTE_NOT_REPRODUCIBLE` | The quote no longer gives the same price (see known limit 3) |
| 409 | `VISIT_SLOT_TAKEN` | Another order became "visit N" first, so this one no longer gets the Nth-visit discount; redeem again |
| 503 | `DATABASE_UNAVAILABLE` | The database cannot be reached |
| 500 | `INVARIANT_VIOLATION` | A safety check refused a price that does not add up (a bug; also counted in a metric) |

---

## What the tests check

| Kind | What it tries to break |
|---|---|
| Unit and property tests (jqwik) | Exact money splits (333/333/334; line discounts always add up to the total). The search finds the **same winner** as a slow try-everything checker on 3,000 random carts, and is never worse than the simple approach. Same cart → same bytes |
| Golden pack ([harness/golden](harness/golden/README.md)) | 40 carts worked out by hand, including 9 traps where the simple approach gives the wrong answer |
| Crowded rule sets (jqwik) | 8–16 overlapping rules in 4 "can't combine" groups, searched with tiny limits so the search is often cut short (in 14% of cases the answer is not the best). Checks that an answer that isn't the best is **always** flagged `searchTruncated`, is never worse than the simple approach, is still valid, is the same every time, and that a bigger limit never gives a worse answer |
| Architecture (ArchUnit) | The pricing core stays pure: no Spring, database, files, clock, randomness or unordered collections. **No code anywhere in the app reads the server's clock**: every time comes from Postgres, so clock differences between servers can't matter |
| Integration (real Postgres 16 in Docker) | 200 simultaneous redemptions → exactly 1 winner; a crash half-way leaves nothing behind; 20 duplicate requests → one order; a publish during load never mixes versions; 50 first-visit orders → 1 discount; 7-day vs 30-day limits; replay after a publish |
| Harness (steps 4–5c) | The same promises against the real two-server setup through nginx, including a server killed mid-run, and the two servers acting like separate machines (clocks 5 hours apart, slower network) |

## Speed (measured)

200 quotes per second, each a 30-line cart, against 500 live rules, on 2 replicas behind nginx,
all on one laptop. After a 1-minute warm-up, over 5 minutes: **p95 about 13 ms, p99 47–49 ms,
0 failed requests.** The target was p95 under 50 ms.

The slowest single request (about 0.6 s) is a rare quote whose search ran all the way to its
limit (see known limit 1).

## What I would do with another week

1. **A smarter search bound** (Lagrangian relaxation of the "can't combine" groups), so the search
   can skip most group combinations. Goal: bring the 0.43% non-cheapest answers close to 0 without
   slowing p99.
2. **Cache the matching rules per menu** (version + set of SKUs), and offer thresholds on the
   discounted total as a rule option.
3. **An outbox table** to send redemption events to other systems, if they need them.
4. **Background simulations** for more than 5,000 orders: start a job, then poll for the result.

## Folder layout

```
app/                  the service (Java 21, Spring Boot 3, JdbcTemplate, Flyway)
  pricing/            the pure pricing core: model, compile, solve, money, trace
  api/ application/   HTTP endpoints, use cases and transactions
  registry/ limits/ persistence/
harness/              tests the system from outside: k6 scripts, invariant checker, golden carts
deploy/               nginx.conf, prometheus.yml
docs/                 DETAILED_DESIGN.md, DECISIONS.md
docker-compose.yml
Design_Doc.pdf        the design doc
```
