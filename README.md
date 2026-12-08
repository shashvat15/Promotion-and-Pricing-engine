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

## Known limits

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
