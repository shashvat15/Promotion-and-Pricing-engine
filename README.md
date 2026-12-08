# Promotion & Pricing Engine (Aptos P3)

Prices carts at the lowest valid total with best-price promotion stacking,
versioned rule sets, replayable quotes and race-safe customer limits.

- Design: [docs/DESIGN.md](docs/DESIGN.md)
- Decisions and deviations: [docs/DECISIONS.md](docs/DECISIONS.md)

## Run

```sh
docker compose up --build
curl localhost/actuator/health            # through nginx, either replica
curl localhost/actuator/health/readiness
```

Prometheus: http://localhost:9090

## Tests

```sh
cd app
./mvnw test                          # everything; integration tests need Docker running
./mvnw test -Dtest=GoldenPackTest    # the 40-cart golden pack (harness/golden/)
```

## Performance (measured)

200 quotes/s of 30-line carts against 500 active rules, 2 replicas behind nginx,
everything on one laptop (60 s warm-up, then 5 min measured):
**p95 12.8 ms, p99 47.6 ms, 0 failed requests** at the chosen node budget of
250,000.

The max was 573 ms: a single tail outlier from a search that ran to the full
budget, against a p99 of 47.6 ms. Reproduce it with
`harness/k6/load.js` (see the file header).

## Known limits

- **Search truncation (D56–D58).** The best-price search stops after 250,000
  nodes per quote, so latency stays bounded. A truncated answer is **always at
  least as good as greedy** and is flagged `searchTruncated: true` in the trace.
  On the deliberately dense generated rule set (40% of item rules in 40
  overlapping exclusivity groups):

  | Node budget | p95 | p99 | Truncated | Not optimal (mean / worst gap) |
  |---|---|---|---|---|
  | 50,000 | 11.3 ms | 24.6 ms | 3.21% | 1.40% (₹100 / ₹724) |
  | **250,000 (chosen)** | 12.8 ms | 47.6 ms | 1.17% | **0.43% (₹92 / ₹691)** |
  | 1,000,000 | 13.2 ms | 82.6 ms ✗ | 0.42% | 0.13% (₹76 / ₹454) |

  250,000 is the largest budget with p99 under 50 ms. The margin is thin
  (2.4 ms), and the budget is configurable (`PRICING_NODE_BUDGET`). Every quote
  stores its budget, so replay is unaffected by a change. The cause is the
  number of exclusivity-group combinations. The planned fix is Lagrangian
  relaxation of the exclusivity constraints, for a tighter bound.
- **Nth-visit offers under concurrency (D52).** An Nth-visit rule is checked
  against *confirmed* visits at quote/redemption time. Two orders in flight at
  once both see N−1 visits, so both can get the Nth-visit discount. The planned
  fix: claim a unique visit slot `(customer, month, n)` at redemption, the same
  way limit claims work. Losing the slot re-prices with
  `CONDITION_NOT_MET:NTH_VISIT_IN_MONTH`. Once-per-30-days limits are **not**
  affected: they are race-safe.
- **Fixed 30-day limit window (D35).** `limit.days` must be 30, because the
  claim SQL uses a fixed window.

_Work in progress: the API guide and full limits list are completed in the last phase._
