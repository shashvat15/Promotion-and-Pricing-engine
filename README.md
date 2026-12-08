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
./mvnw test                          # everything (unit, property, golden, architecture)
./mvnw test -Dtest=GoldenPackTest    # the 40-cart golden pack (harness/golden/)
```

_Work in progress: API, tests and known limits are added phase by phase._
