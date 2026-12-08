# Promotion & Pricing Engine (Aptos P3)

Prices any cart at the **lowest valid total** under stacked promotions, explains every rule it
applied or rejected, reproduces any past quote exactly, and enforces once-per-30-days customer
limits even when two branches redeem in the same second.

- **Design:** [docs/DESIGN.md](docs/DESIGN.md), which describes what is built.
- **Every decision and deviation:** [docs/DECISIONS.md](docs/DECISIONS.md) (D1–D60).
- **Harness** (load, redemptions, mid-load publish, invariant checker, golden pack):
  [harness/README.md](harness/README.md).

## Run it

```sh
docker compose up --build -d          # postgres, 2 app replicas, nginx on :80, prometheus on :9090
curl localhost/actuator/health/readiness
```

`docker compose up` starts everything. A replica reports ready only once its database is reachable
and its rule sets are compiled; nginx starts after both replicas are ready. The first build downloads
Maven dependencies and takes a few minutes. `docker compose down -v` stops everything and wipes the
data.

## API by example

These outputs are from a real run. Money is always integer minor units (paise).

```sh
# 1. Create a rule set (draft), then publish it. It takes effect 2 s later on every replica at once.
curl -X POST localhost/rule-sets -H 'Content-Type: application/json' -d '{"rules": [
  {"id": "X", "priority": 0, "level": "ITEM", "benefit": {"type": "BUY_X_GET_Y",
     "buy": {"scope": {"skus": ["shirt"]}, "count": 2}, "get": {"scope": {"skus": ["cap"]}, "count": 1}}},
  {"id": "Y", "priority": 0, "level": "ITEM", "scope": {"categories": ["shirts"]},
   "benefit": {"type": "PERCENT_OFF", "basisPoints": 4000}},
  {"id": "CAP-ONCE", "limitKey": "cap-300", "priority": 0, "level": "ITEM", "scope": {"skus": ["cap"]},
   "benefit": {"type": "FIXED_OFF", "amountMinor": 300}, "limit": {"type": "ONCE_PER_CUSTOMER_PER_DAYS", "days": 30}}]}'
# {"version":1}
curl -X POST localhost/rule-sets/1/publish
# {"version":1,"effectiveAt":"2026-12-08T15:33:54.785619Z"}

# 2. Quote. The problem's worked example: greedy would take X (4000); the optimum is Y on both shirts.
curl -X POST localhost/quotes -H 'Content-Type: application/json' -d '{"customerId": "cust-42",
  "branchId": "branch-4", "currency": "INR", "lines": [
  {"sku": "shirt", "category": "shirts", "unitPriceMinor": 2000, "quantity": 2},
  {"sku": "cap", "category": "hats", "unitPriceMinor": 1000, "quantity": 1}]}'
# {"quoteId":"a79334b2-…","version":1,"grossMinor":5000,"discountMinor":1900,"totalMinor":3100,
#  "lines":[{"sku":"shirt","quantity":2,"grossMinor":4000,"itemDiscountMinor":1600,"orderDiscountShareMinor":0,
#            "netMinor":2400,"unitIds":["shirt#1","shirt#2"]}, {"sku":"cap", … "netMinor":700,"unitIds":["cap#1"]}],
#  "trace":{"applied":[{"rule":"CAP-ONCE","units":["cap#1"],"saving":300},
#                      {"rule":"Y","units":["shirt#1","shirt#2"],"saving":1600}],
#           "rejected":[{"rule":"X","reason":"WORSE_TOTAL"}],"version":1,"engineVersion":"1.0.0","searchTruncated":false}}

# 3. Replay: re-prices the stored cart under the quote's own version, context, time and node budget.
curl localhost/quotes/a79334b2-…/replay
# {"original":{…},"replayed":{…},"originalHash":"a9576872…","replayedHash":"a9576872…","match":true}

# 4. Redeem (claims the once-per-30-days offer for 10 minutes), then confirm after payment.
curl -X POST localhost/redemptions -H 'Content-Type: application/json' -H 'Idempotency-Key: order-1001' \
     -d '{"quoteId": "a79334b2-…"}'
# {"redemptionId":"811b3c26-…","status":"PENDING_PAYMENT","totalMinor":3100,"trace":{…},
#  "reservedUntil":"2026-12-08T15:43:55.667333Z"}
curl -X POST localhost/redemptions/811b3c26-…/confirm
# {"status":"CONFIRMED"}
```

| Status | Code | When |
|---|---|---|
| 422 | `INVALID_RULE_SET` | Rule set fails parsing or validation; **every** error is listed with its path, and nothing is stored |
| 422 | `INVALID_REQUEST` | Cart is invalid (missing fields, duplicate SKU, quantity < 1, > 100 lines, …) |
| 400 | `MALFORMED_REQUEST` | Body is not the expected JSON (e.g. a fractional price); a missing `Idempotency-Key` |
| 404 | `NOT_FOUND` | Unknown quote, rule-set version or redemption |
| 409 | `ALREADY_PUBLISHED` · `IDEMPOTENCY_KEY_REUSED` · `RESERVATION_EXPIRED` · `QUOTE_NOT_REPRODUCIBLE` | See D41, D48, D49, D51 |
| 503 | `DATABASE_UNAVAILABLE` | No in-memory fallback: without the database, quotes cannot be stored and limits cannot be protected |
| 500 | `INVARIANT_VIOLATION` | The invariant guard refused a price that does not add up (a bug; counted in a metric) |

A repeated `Idempotency-Key` returns the identical response, even while the first call is still
running. Rule JSON reference: [DESIGN.md, Rule JSON](docs/DESIGN.md#rule-json).

## Tests

```sh
cd app
./mvnw test                          # all 147: unit, property, golden, architecture, Testcontainers (needs Docker)
./mvnw test -Dtest=GoldenPackTest    # the 40-cart golden pack, 9 greedy traps
```

| Layer | What it tries to break |
|---|---|
| Unit + jqwik properties | Exact money (333/333/334, line discounts always sum to the total, the order stage never lowers the total as net rises); branch-and-bound returns the **identical winner** as a brute-force oracle on 3,000 random carts and is never worse than greedy; same cart → same bytes |
| Golden pack | 40 hand-computed carts. Each is checked against the engine, the brute-force optimum and, for the 9 traps, greedy's worse answer. All must complete without truncation |
| Architecture (ArchUnit) | `pricing.*` must stay pure: no Spring, JDBC, I/O, clock, `now()`, randomness or hash-ordered collections |
| Integration (Postgres 16 in Docker) | 200 concurrent redemptions → exactly 1 winner; a crash mid-transaction leaves nothing; idempotency under 20 concurrent duplicates; a mid-load publish never mixes versions; the exact `effective_at` boundary; single-flight compile on a stale replica; replay after a publish; a 422 changes nothing |
| Harness, against the running stack | See [harness/README.md](harness/README.md). Last run: **8/8 invariants hold over 84,236 quotes** |

The test JVM runs in UTC, and `docker-java.properties` pins Docker API 1.44 for Docker Engine 29
(D42). Nothing on your machine needs to change.

## Performance (measured)

200 quotes/s of 30-line carts against 500 active rules, 2 replicas behind nginx, everything on
one laptop (Docker VM: 16 CPUs, 7.9 GB), 60 s warm-up then 5 min measured:
**p95 12.8 ms, p99 47.6 ms, 0 failed requests** at the chosen node budget of 250,000.

The max was 573 ms: a single tail outlier from a search that ran to its full budget, against a p99
of 47.6 ms. A search is cut off by node count, never by time, so the same cart always gets the same
answer.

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

  250,000 is the largest budget with p99 under 50 ms. The margin is thin (2.4 ms), and the budget
  is configurable (`PRICING_NODE_BUDGET`). Every quote stores its budget, so replay is unaffected
  by a change. The cause is the number of exclusivity-group combinations; the fix is listed below.
- **Spend threshold on gross (design assumption).** An order threshold is tested on the gross
  subtotal, before item discounts, while the discount is taken from the net. A customer can meet a
  threshold with items that are then discounted below it. This keeps the item search and the order
  stage independent and exact (D9).
- **Replay after an engine change.** A quote replays under its own rule-set version, context, time
  and node budget, but with today's engine code. If a code change alters a price, replay shows
  `match: false` with both `engineVersion`s visible (D40), and redeeming that quote is refused with
  `QUOTE_NOT_REPRODUCIBLE` rather than charging a price the customer never saw (D51). Keeping old
  engines runnable is out of scope.
- **Nth-visit offers under concurrency (D52).** An Nth-visit rule is checked against *confirmed*
  visits. Two orders in flight at once both see N−1 visits, so both can get the Nth-visit discount.
  Once-per-30-days limits are **not** affected: they are race-safe.
- **Fixed 30-day limit window (D35).** `limit.days` must be 30, because the claim SQL uses a fixed
  window.
- **Out of scope:** authentication, tax, multi-currency carts and a real payment provider. Latency
  numbers come from one laptop running every service at once.

## What I would do with another week

1. **Lagrangian relaxation of exclusivity constraints.** A group-level bound tight enough to prune
   most group combinations, the measured cause of truncation (D56). The goal is to cut the 0.43%
   of non-optimal answers without raising p99.
2. **Nth-visit slot claims.** Claim a unique `(customer, month, n)` row at redemption, with the
   same pattern as limit claims, and re-price with `CONDITION_NOT_MET` when the slot is lost (D52).
3. **Configurable limit windows.** `make_interval(days => :days)` in the claim and context SQL, so
   `limit.days` can be any value (D35).
4. **Rule simulation (Level 3).** `POST /simulations`: re-price last week's stored carts under a
   draft version. The pure core makes this a batch loop with no new pricing code.
5. **A candidate cache per (version, SKU set)** for repeated menus, and net-subtotal thresholds as a
   rule option, handled in the search leaves.
6. **An outbox table** for redemption events, if downstream systems need them.

## Repository layout

```
app/                  the service (Java 21, Spring Boot 3, JdbcTemplate, Flyway)
  pricing/            the pure core: model, compile, solve, money, trace, core
  api/ application/   HTTP, use cases and transactions
  registry/ limits/ persistence/
harness/              everything that drives the system from outside: k6, checker, golden pack
deploy/               nginx.conf, prometheus.yml
docs/                 DESIGN.md, DECISIONS.md
docker-compose.yml
```
