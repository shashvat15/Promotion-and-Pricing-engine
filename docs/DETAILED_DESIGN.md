# P3 Promotion & Pricing Engine — Design

Kishore Shashvat · living version of the design doc. The original PDF is kept in
the repo root. Every change since then is logged in [DECISIONS.md](DECISIONS.md),
and entries are referenced here as (Dn).

## Summary and the hard core

The engine prices any cart at the lowest valid total, explains every rule it
applied or rejected, reproduces any past quote exactly, and targets p95 under
50 ms for a 30-line cart against 500 rules at 200 requests per second.

The design is built around one principle: **a pure, in-memory pricing core
wrapped by a thin stateful shell**. The core is a function
`price(ruleSnapshot, cart, customerContext, quoteTime, excluded)` with no
database, clock or randomness. Everything hard is either inside that function
(search, money) or in three narrow pieces of state (versions, limit claims,
quotes).

| Hard core | Why the naive approach fails | Design answer | Proven by |
|---|---|---|---|
| Best-price stacking | Greedy takes the biggest single saving and uses up units a better combination needed (2 shirts + cap: greedy 4000, optimum 3400) | Split the cart into independent components, then exact branch-and-bound seeded with the greedy answer, under a fixed node budget | 40-cart golden pack, brute-force oracle property test, never-worse-than-greedy property |
| Determinism and replay | Hash-map iteration order, time-based cut-offs and edited rules give different answers for the same cart | Pure core, canonical ordering everywhere, immutable rule versions; each quote stores version + cart + customer context + result hash | 1,000-run identical-trace test, replay of 200 quotes across a mid-load publish |
| Customer limits under concurrency | Check-then-write lets two branches redeem the same once-per-30-days offer in the same second | One conditional upsert on a single Postgres row per (customer, limit key), using the database clock, with a 10-minute reservation | 200 concurrent redemptions over 2 replicas: exactly 1 succeeds |
| Money exactness | Floats and naive proportional splits lose or invent paise | Integer minor units end to end; largest-remainder spread with ties to the last line | Property test: line discounts sum exactly to the total discount on every quote |

## Assumptions and scope decisions

- **Money.** All amounts are `long` minor units (paise), one currency per cart.
  Percentages are basis points. A per-unit percentage discount rounds half-up
  to one minor unit.
- **Prices.** The cart carries each line's SKU, category and unit price from
  the menu service (mocked in the harness). The quote stores them, so a replay
  never depends on today's menu. A SKU may appear on only one line; a duplicate
  is rejected with 422 (D14).
- **Stacking.** Item-level promotions are non-stackable: each unit is used by
  at most one. Order-level promotions stack on top of item-level ones, at most
  one per exclusivity group, and use no units. A `null` group counts as a
  group of its own (D9).
- **Spend threshold.** The threshold is tested on the gross subtotal (before
  item discounts). The order-level discount is computed on the item-level net
  subtotal. Alternative: test on net, which moves the check into the search
  leaves and slows it down.
- **Buy X get Y.** The free units are the cheapest `get.count` units among the
  get-eligible units in the application. With the same buy and get scope this
  is the classic 3-for-2 (D11).
- **Nth visit in a month.** The order being priced is the customer's Nth
  confirmed order in the calendar month, Asia/Kolkata time. Visits are counted
  when a redemption is confirmed.
- **Once per N days (default 30).** A rolling window of `limit.days` (1–365, D64)
  from the last confirmed redemption, keyed by the rule's stable `limitKey`. A new version that edits
  the offer keeps the key, so limits survive republishing.
- **Quote lifetime.** A quote is valid for 15 minutes. Redeeming a valid quote
  reuses its version. An expired quote is re-priced under the active version.
- **Tie-break** (D2, D27). Between item-level solutions, in order:
  1. lower total;
  2. higher **priority score**: the sum, over every discounted unit, of the
     priority of the rule covering it (a priority-50 bundle over 2 units scores
     100; two priority-30 per-unit rules score 60);
  3. at the smallest rule ID applied a different number of times, prefer more
     applications;
  4. at the smallest (rule ID, SKU) key where units consumed differ, prefer the
     larger count.

  Steps 1–2 add up per unit; steps 3–4 settle at a key that belongs to exactly
  one component. So solving components separately gives the same winner as
  solving the whole cart, and the per-unit leaf rule in branch-and-bound (max
  saving → max priority → min rule ID) is exact. The proof is in D27.
  Order-level rules use no units, so inside the order stage they compare on
  priority once each.
- **Out of scope.** Authentication, tax, multi-currency carts, a real payment
  provider.

## High-level design

Two stateless replicas share one Postgres. The pricing core never touches the
database, so a quote costs exactly one indexed read (customer context) and one
insert (the quote).

```
   App and till            Marketing console          Test harness
   /quotes, /redemptions   publishes rule sets        golden pack, k6, checker
            \                     |                      /
             +------------- nginx load balancer --------+
                                  |
   +--------- Pricing service: 2 stateless replicas (Java 21, Spring Boot) ---------+
   |  API layer                                 Rule registry                       |
   |  quote, redemption, publish, replay        compiled versions, LRU of 32,       |
   |  Idempotency-Key on redemptions            single-flight compile on a miss;    |
   |  one read: DB now + version + context      pre-compile on NOTIFY + 2 s poll    |
   |                                                                                |
   |  Pricing core (pure function)              Limit service                       |
   |  select, compress, split, solve,           one conditional upsert per claim    |
   |  order stage, spread, trace, hash          10-min reservation, confirm on pay  |
   |  branch-and-bound, 250,000-node budget     all expiry checks use DB clock      |
   |  no database, clock or randomness                                              |
   +--------------------------------------------------------------------------------+
                 | versions, quotes, claims                      | metrics
   PostgreSQL 16: single source of truth                  Prometheus
   rule_set_version (append-only), active_rule_set        p95 latency per endpoint
   quote, redemption, customer_offer_limit,               solver nodes, truncations
   customer_visit
```

### Quote: `POST /quotes`

1. The API validates the cart: positive counts, one currency, at most 100
   lines, no duplicate SKU.
2. One query, at one database `now()`, returns three things (D43):
   - that `now()`;
   - the rule-set version in force at that `now()`;
   - the customer context: confirmed orders in the IST month of that `now()`,
     and the limit keys in use at that `now()`.
3. The compiled version comes from the registry: from memory, or compiled once
   on a miss (single-flight). That one object prices the whole request.
4. `PricingEngine.price(...)` returns the total, lines, trace and result hash.
   `quoteTime` is the database `now()` from step 2.
5. The quote row is inserted with `quoted_at` = that same `now()`. Only then
   does the response go out with `quoteId` and `version`.

### Redeem: `POST /redemptions`, then `POST /redemptions/{id}/confirm`

1. Begin a transaction and insert the redemption as `IN_PROGRESS` with its
   `Idempotency-Key` (`ON CONFLICT DO NOTHING`).
   - A duplicate key, even a concurrent one, blocks on the unique index, then
     returns the stored response: the same 201 and the same body.
   - The same key for another quote is a 409 (D48).
2. Load the quote. If it is under 15 minutes old on the database clock, price it
   on its stored basis. Otherwise re-price on a fresh basis: database `now()`,
   the version in force, fresh context (D46).
3. Claim, in savepoint rounds (D44). Each round runs the claim upsert once for
   every distinct limit key the current price applies (D47), and once for the
   Nth-visit slot it relies on (D65).
   - If any claim is lost, the round rolls back to the savepoint, those rules
     are excluded, the cart is re-priced, and a new round starts.
   - Only the final round's claims are kept.
4. If the price differs from the requested quote, insert it as a new quote row
   and point the redemption at it (D4). Store final lines, trace, claimed limit
   keys and response as `PENDING_PAYMENT`, with
   `reserved_until = now() + 10 min`. Then commit.
5. Confirm runs one transaction with the redemption row locked (D49).
   - Already confirmed: return CONFIRMED again.
   - Expired, or any claim no longer held unexpired: 409
     `RESERVATION_EXPIRED`, and nothing changes.
   - Otherwise: claims become `CONFIRMED`, `customer_visit` is incremented for
     the IST month of `now()`, and the redemption becomes `CONFIRMED`.

Every time inside a redemption is Postgres `now()`, which is the transaction
start time, so the whole redemption shares one instant (D50).

### Publish: `POST /rule-sets/{version}/publish`

1. Parse, validate and compile the draft. Any error returns 422 and nothing
   changes.
2. One transaction does three things:
   - marks the version `PUBLISHED`;
   - sets `previous_version_id` to the version in force right now, then moves
     `version_id` with `effective_at = now() + 2 s`;
   - sends `NOTIFY`.
3. Each replica pre-compiles the new version on NOTIFY or the 2 s poll. From
   `effective_at`, the database hands the new version to every request on every
   replica (D43).

### Replay: `GET /quotes/{id}/replay`

1. Load the quote and its version from the LRU cache, or load and compile it.
2. Price the stored cart with the stored customer context (including limit
   states and exclusions) and the stored quote time.
3. Return the new result, both hashes and `match: true | false`.

### Simulate: `POST /simulations` (Level 3, D62)

"What would last week's orders have cost under this draft?"

1. Compile the requested version, which may be an unpublished draft, for this
   request only. It is never cached or activated.
2. Load the CONFIRMED redemptions created in the window. The default window
   is the 7 days before database `now()`, at most 5,000 orders.
3. Re-price each order on its own stored basis (cart, customer context, quote
   time, node budget) with only the rule set swapped.
4. Return the totals, the difference, cheaper/dearer/unchanged counts and the
   20 largest per-order changes. Nothing is written.

## Data model

PostgreSQL 16 is the only datastore. Rule versions are append-only, quotes
double as the audit log, and every limit decision lives on one row per customer
and offer. Redis is not used: the one place it would help (claims with a TTL)
is covered by a conditional upsert with an expiry column.

| Table | Key columns | Purpose |
|---|---|---|
| `rule_set_version` | `version_id` PK, `content jsonb`, `content_sha256`, `status` (DRAFT, PUBLISHED), `created_by`, `created_at` | Immutable rule sets; a published row is never updated or deleted |
| `active_rule_set` | single row `id = 1`, `version_id`, `previous_version_id`, `effective_at`, `updated_at` | The one pointer that publishing moves; version in force = `effective_at <= now() ? version_id : previous_version_id` (D43) |
| `quote` | `quote_id uuid` PK, `version_id`, `engine_version`, `customer_id`, `branch_id`, `quoted_at`, `cart jsonb`, `customer_context jsonb`, `total_minor`, `discount_minor`, `lines jsonb`, `trace jsonb`, `result_sha256` | Everything needed to replay and audit a price |
| `redemption` | `redemption_id` PK, `idempotency_key` UNIQUE, `quote_id` (the quote it was priced with), `requested_quote_id`, `status` (IN_PROGRESS, PENDING_PAYMENT, CONFIRMED, EXPIRED), `reserved_until`, `final_total_minor`, `lines jsonb`, `trace jsonb`, `claimed_limit_keys jsonb`, `response jsonb`, `created_at` | The state-changing side; stores the response for idempotent replays (V2 columns: D45) |
| `customer_offer_limit` | PK (`customer_id`, `limit_key`), `state` (RESERVED, CONFIRMED), `holder_redemption_id`, `reserved_until`, `last_redeemed_at`, `window_days` | Linearisable once-per-N-days claims (D7, D64) |
| `customer_visit` | PK (`customer_id`, `month`), `confirmed_orders` | Input to Nth-visit rules |
| `customer_visit_slot` | PK (`customer_id`, `month`, `n`), `state` (RESERVED, CONFIRMED), `holder_redemption_id`, `reserved_until` | Linearisable Nth-visit slot claims: at most one order is visit n (D65) |

Indexes beyond primary keys: `quote (customer_id, quoted_at)` for audit lookups
and `redemption (status, reserved_until)` for the expiry job.

Schema details (`V1__schema.sql`):
- Version 0, an empty published rule set, is seeded and active, so a fresh
  system is ready (D36).
- A trigger refuses any UPDATE or DELETE of a published row.
- `customer_visit.month` is `'YYYY-MM'` in Asia/Kolkata time.
- `limit.days` must be 30, because the claim SQL uses a fixed 30-day window
  (D35).

The customer-context read is a single round trip. A limit key counts as used
while it is CONFIRMED within the last 30 days or RESERVED by a live redemption.
That is exactly the opposite of the upsert's "can be claimed" condition, and it
uses the same database clock.

### Rule JSON

A rule separates **what it gives** (benefit), **what it touches** (scope),
**when it is allowed** (conditions) and **how often** (limit).

```json
{
  "id": "R-SHIRT-40",
  "limitKey": null,
  "priority": 50,
  "exclusivityGroup": "APPAREL",
  "level": "ITEM",
  "scope": { "categories": ["shirts"], "skus": [] },
  "conditions": [ { "type": "NTH_VISIT_IN_MONTH", "n": 3 } ],
  "benefit": { "type": "PERCENT_OFF", "basisPoints": 4000 },
  "limit": { "type": "ONCE_PER_CUSTOMER_PER_DAYS", "days": 30 }
}
```

A rule set is `{"rules": [ ... ]}` (D19). Unknown fields are rejected, and every
number must be an integer. The top-level `scope` is used only by PERCENT_OFF and
FIXED_OFF. The multi-unit benefits carry their own scopes:

```json
{"type": "BUY_X_GET_Y",
 "buy": {"scope": {"categories": ["shirts"]}, "count": 2},
 "get": {"scope": {"skus": ["cap"]}, "count": 1}}

{"type": "BUNDLE_PRICE", "bundlePriceMinor": 2500,
 "items": [{"scope": {"skus": ["shirt"]}, "count": 1},
           {"scope": {"skus": ["cap"]},   "count": 1}]}

{"type": "ORDER_THRESHOLD", "minGrossMinor": 100000, "basisPoints": 1000}
```

| Benefit type | Level | Fields and limits |
|---|---|---|
| `PERCENT_OFF` | Item | `basisPoints` 1–10000; needs `scope` |
| `FIXED_OFF` | Item | `amountMinor` ≥ 1 (capped at unit price); needs `scope` |
| `BUY_X_GET_Y` | Item | `buy` and `get`, each `{scope, count}`; `buy + get ≤ 6` (D1); the cheapest get-eligible units in the mix are free (D11, D24) |
| `BUNDLE_PRICE` | Item | `items` list of `{scope, count}`, 2–6 units in total (D22); `bundlePriceMinor` ≥ 0 |
| `ORDER_THRESHOLD` | Order | `minGrossMinor`; exactly one of `amountMinor` or `basisPoints` |

The validator also checks:
- rule IDs are unique;
- `level` matches the benefit;
- `limit` and `limitKey` are given together;
- NTH_VISIT_IN_MONTH has `n ≥ 1`;
- no exclusivity group mixes ITEM and ORDER rules (D20).

Every error is reported at once, with its path, in the 422.

## Consistency model

Each kind of state gets its own guarantee: rule versions are **eventually
consistent across replicas but never mixed inside a quote**, limit claims are
**linearisable per customer and offer**, and quotes are **durable before they
are returned**.

### Rule versions: the database decides, per request (D43)

- Published versions are immutable rows. Publishing changes only the
  `active_rule_set` pointer, in one transaction, and sends
  `NOTIFY rules_published`. The pointer holds two versions:
  - `version_id`, in force from `effective_at` (publish time + 2 s, database
    clock);
  - `previous_version_id`, in force until then.
- **Every quote asks the database which version is in force**, in the same
  single query that reads the customer context, and at that query's `now()`.
  All replicas therefore switch at exactly the same instant on one clock. Replica
  clock skew, a lost NOTIFY or a restart cannot make two replicas disagree.
  `now()` is also stored as `quoted_at` and passed to the core as `quoteTime`,
  so version choice, audit timestamp and time-based rules share one instant.
- A publish that lands while another is still in its 2-second window keeps the
  version actually in force as `previous_version_id`. A version replaced within
  its window is never served.
- **No quote mixes versions**: the request prices with one compiled object for
  that version.
- The registry compiles any published version on demand, **single-flight**
  (`computeIfAbsent` → one `CompletableFuture` per version). A replica that
  missed a publish compiles it once, however many requests arrive together. It
  keeps an LRU of 32 versions for replay.
- `VersionWatcher` only pre-compiles, so that miss is rare. It reacts to
  `LISTEN` on a dedicated connection and to a 2-second poll. At start-up it
  compiles both versions the pointer can resolve to before readiness turns UP
  (the `ruleRegistry` health check).
- Publishing an already published version is a 409. Rolling back means creating
  a new draft with the old content (D41).

### Customer limits: one atomic statement

A redemption claims each once-per-N-days offer with a single conditional
upsert. Postgres locks the conflicting row and re-evaluates the `WHERE` on its
latest version, so concurrent claims on either replica serialise and exactly
one wins. All times come from the database clock, so replica clock skew cannot
open a window.

```sql
INSERT INTO customer_offer_limit (customer_id, limit_key, state, holder_redemption_id, reserved_until, window_days)
VALUES (:customer, :limitKey, 'RESERVED', :redemption, now() + interval '10 minutes', :ruleWindowDays)
ON CONFLICT (customer_id, limit_key) DO UPDATE
   SET state = 'RESERVED',
       holder_redemption_id = EXCLUDED.holder_redemption_id,
       reserved_until = EXCLUDED.reserved_until,
       window_days = EXCLUDED.window_days
 WHERE (customer_offer_limit.state = 'RESERVED'  AND customer_offer_limit.reserved_until < now())
    OR (customer_offer_limit.state = 'CONFIRMED'
        AND customer_offer_limit.last_redeemed_at < now() - make_interval(days => EXCLUDED.window_days))
RETURNING holder_redemption_id;   -- no row returned = claim lost
```

Two changes from the original statement:
- The `state = 'RELEASED'` branch is removed, because nothing ever sets that
  state (D7).
- The fixed `interval '30 days'` is replaced by the redeemed rule's own window
  (D64).

**Nth-visit slots (D65)** use the same pattern on `customer_visit_slot
(customer, month, n)`:
- A redemption whose price applies an Nth-visit rule claims slot n, in the same
  savepoint round as its limit claims.
- A lost slot becomes a "taken" slot in the customer context. The cart is
  re-priced and the rule fails its condition (`CONDITION_NOT_MET`).
- At redemption, visit numbers confirmed since the quote are also marked taken.
- At confirm, the order counts as visit n only if exactly n−1 visits are
  confirmed; otherwise 409 `VISIT_SLOT_TAKEN`, and redeeming again gives the
  correct price.

- **Where the claim lives:** quoting never claims; it is read-only. It does
  read limit states, so a quote does not promise an offer the customer has
  already used (D13). Creating a redemption reserves the claim for 10 minutes.
  Confirming payment flips it to `CONFIRMED` and sets `last_redeemed_at`.
- **Abandoned orders:** no sweeper is needed for correctness. An expired
  reservation can simply be taken by the next claim (lazy expiry). A
  1-minute job only marks the redemption `EXPIRED`, for reporting.
- **Late confirm:** confirm updates the row only if this redemption still
  holds an unexpired reservation. Otherwise it returns
  `409 RESERVATION_EXPIRED` and the client redeems again.
- **Losing a claim** is not an error. The order is re-priced with that rule
  excluded, and the trace records `CUSTOMER_LIMIT_REACHED`.

### Idempotency

Creating a redemption, claiming limits and recording the response happen in
one transaction that starts by inserting the redemption with its
`Idempotency-Key` (unique). A concurrent duplicate blocks on that index, then
reads and returns the stored response. A crash rolls the whole transaction
back, so a retry starts clean. Quotes are read-only and need no key.

### Determinism rules

- No `HashMap` / `HashSet` iteration on the pricing path: sorted lists and
  `TreeMap`, keyed by rule ID and SKU.
- The search is single-threaded per quote, and its cut-off is a **node count,
  never a time limit**.
- No clock inside the core: `quoteTime` is an argument, stored on the quote.
- Results are serialised to canonical JSON (sorted keys) and hashed;
  `result_sha256` is the replay check.

## Low-level design

Everything that decides a price sits in `pricing.*`, which imports no Spring,
JDBC or clock classes. An ArchUnit test fails the build if that boundary is
crossed.

| Package | Contents | Depends on |
|---|---|---|
| `api` | `QuoteController`, `RuleSetController`, `RedemptionController`, `SimulationController`; DTOs; `CartValidator`; `ApiExceptionHandler` (stable error codes, D39) | `application` |
| `application` | `QuoteService`, `ReplayService`, `PublishService`, `RedemptionService`, `SimulationService` (transactions live here); `QuotePricer` (prices on a basis and stores it, shared by all three); `PricingMetrics`; `ReservationExpiryJob` | `pricing.*`, `registry`, `limits`, `persistence` |
| `pricing.model` | `Rule`, the five `Benefit` records, `NthVisitInMonth` (`Condition`), `Limit`, `Scope`, `Cart`, `CustomerContext`, `UnitPool`, `Application` (immutable records, plain data, D6) | nothing |
| `pricing.compile` | `RuleParser` + `JsonFields` (structure), `RuleValidator` (values), `RuleCompiler`, `CompiledRuleSet` (TreeMap indexes by SKU and category) | `pricing.model` |
| `pricing.solve` | `CandidateGenerator` (+ `OfferEnumerator`), `ComponentSplitter`, `GreedySolver`, `BranchAndBoundSolver` (+ `DominatedRules`, D56), `SolutionOrder` (the D2/D27 tie-break), `ItemSearch` (candidates → split → solve), `OrderStage` | `pricing.model`, `pricing.money` |
| `pricing.money` | `LargestRemainderAllocator`, `Rounding` | nothing |
| `pricing.trace` | `TraceBuilder`, `RejectionReason`, `Trace` records, `CanonicalJson`, `ResultHasher` | `pricing.model` |
| `pricing.core` | `PricingEngine` (the pipeline), `UnitAssigner` (stable unit ids, D3 spread), `InvariantGuard` | all `pricing.*` |
| `registry` | `RuleRegistry` (compiled versions, LRU of 32, single-flight compile, D43), `VersionWatcher` (pre-compiles on NOTIFY + 2 s poll), `RuleRegistryHealthIndicator` (readiness) | `pricing.compile`, `persistence` |
| `limits` | `LimitClaimRepository` (the claim upsert and confirm), `VisitCounter` | JDBC |
| `persistence` | `RuleSetRepository`, `QuoteRepository`, `RedemptionRepository`, `CustomerContextRepository` (the single quote-inputs read) | JDBC, `pricing.*` records |
| `harness/` | Separate from the app: `checker/` (Java invariant checker), `k6/` (seeded data generator, load, redemptions, mid-load publish), `golden/` (40 carts) | HTTP API and DB only |

The brute-force oracle lives only in `app/src/test`. The golden JSON lives in
`harness/golden/` and is run in-process by a parameterised JUnit test (D15).

### Core types

```java
// pricing.core: pure function, safe to call from tests, replay and simulation
// IDs, SKUs and categories are plain Strings (D18). One concrete engine (D28).
public final class PricingEngine {
    public PricingEngine(long nodeBudget) { ... }
    public PricingOutcome price(CompiledRuleSet rules, Cart cart, CustomerContext ctx,
                                Instant quoteTime, SortedSet<String> excludedRuleIds);
}

public record PricingOutcome(PricingResult result, String canonicalJson, String resultSha256, long searchNodes) {}
public record PricingResult(long version, String engineVersion, long grossMinor, long discountMinor,
                            long totalMinor, List<LineResult> lines, Trace trace) {}       // hashed (D30)
public record Trace(List<AppliedRule> applied, List<RejectedRule> rejected, long version,
                    String engineVersion, boolean searchTruncated) {}

public record Rule(String id, String limitKey, int priority, String exclusivityGroup,
                   Level level, Scope scope, List<Condition> conditions,
                   Benefit benefit, Limit limit) {}

public sealed interface Benefit
        permits PercentOff, FixedOff, BuyXGetY, BundlePrice, OrderThreshold {}

public sealed interface Condition permits NthVisitInMonth {
    boolean holds(CustomerContext ctx, Instant quoteTime);
}

// One concrete way to apply a rule: how many units of each SKU it uses and what it saves
public record Application(Rule rule, List<Integer> consumed, long savingMinor) {}   // D18

// No Solver interface (D26): one production solver; the brute-force oracle is test code.
public static SearchResult ItemSearch.solve(UnitPool pool, List<Rule> rules, long nodeBudget);

public final class CompiledRuleSet {          // built once per publish, never mutated
    final long versionId;
    final NavigableMap<String, List<Rule>> bySku;
    final NavigableMap<String, List<Rule>> byCategory;
    final List<Rule> orderLevel;
}
```

`CandidateGenerator` turns a rule into its applications with one exhaustive
`switch` over the sealed `Benefit` type. Adding a benefit type means adding a
record and a `case`, and the compiler flags any missing case (D6).

### Pricing pipeline

1. **Select.** Collect rules from `bySku` and `byCategory` for the cart's SKUs
   only (typically 10 to 40 of 500). Drop rules whose conditions fail
   (`CONDITION_NOT_MET`), and rules that are in `excluded` or whose limit is
   used in the customer context (`CUSTOMER_LIMIT_REACHED`).
2. **Compress.** Turn lines into a `UnitPool` of (SKU, unit price, count),
   sorted by SKU. The search works on counts. Unit IDs such as `shirt#1` are
   attached only at the end, which removes symmetric duplicate solutions.
3. **Split.** Union-find over SKUs: a rule joins every SKU it touches, and
   rules in the same exclusivity group are joined too. Each connected
   component is solved independently.
4. **Generate candidates.** Percent and fixed rules give one per-unit saving
   per SKU. Bundles and buy X get Y give one application per distinct
   combination of SKU counts that fills the offer (D1). A bundle saves the sum
   of member prices minus the bundle price, and is dropped if that is not
   positive. Buy X get Y saves the price of the cheapest `get.count`
   get-eligible units in the combination (D11, D24). A rule that matches but
   cannot be filled is traced `INSUFFICIENT_UNITS` (D12). Enumeration stops at
   2,000 mixes per rule and flags the result `searchTruncated` (D21). Only a
   pathological cart reaches this, e.g. 30 SKUs of one category in a 3-unit
   bundle.
5. **Solve** with branch-and-bound (D5):
   1. Seed the best-so-far answer with the greedy answer, so the result is never worse than greedy.
   2. At the root, for each exclusivity group with at least 2 matching rules
      in the component, enumerate one of those rules or none (D10).
   3. Branch on how many times each multi-unit application (bundle, buy X get
      Y) is used, in order of saving descending, then rule ID.
   4. At a leaf, give every remaining unit its best per-unit rule: max saving,
      then max priority, then min rule ID. This is exact for the total and for
      the whole tie-break, because per-unit rules do not interact once groups
      are fixed (D27).
   5. Prune with the bound below. Stop at 250,000 nodes (D58) and return the
      best-so-far answer with `searchTruncated = true`. The budget is per quote
      and shared by its components, which are solved in cart order (D25).
6. **Order stage** (D9, D23). Among order-level rules whose `minGrossMinor` is
   met, pick the best per exclusivity group (a `null` group is its own group),
   ranked by the exact value `net×bp + 10000×fixed`, then higher priority, then
   smaller ID. The groups stack. The stacked discount is
   `round_half_up(net × Σbp / 10000) + Σfixed`, capped at the item-level net,
   then split back to the rules with the largest-remainder allocator for the
   trace. One rounding keeps the final total non-decreasing in net. That is
   why solving the item search first and the order stage second is still
   exact.
7. **Assign units.** Applications, in rule-ID order, take the lowest-index
   free units of each SKU, giving stable IDs such as `shirt#1`.
8. **Spread, trace, hash.** Item savings go to lines: a per-unit rule's saving
   stays on its unit, and a bundle or buy-X-get-Y saving is spread over all
   its units in proportion to unit price (D3). The order-level discount is
   spread over lines, in cart order, by item-level net (D31). The hash covers
   the result without the quote ID (D30). Then build the trace, serialise canonically, hash
   it, and run the invariant guard.

### Pruning bound

For a node with saving `S` so far and remaining units `R`:

```
UB = S + Σ_{u ∈ R}  max_{a ∋ u}  ceil( saving(a) / |a| )
```

It is valid because the chosen applications are disjoint, and each
application's saving equals the sum of its per-unit shares, none of which
exceeds that unit's maximum (rounded-up) ratio (D8). A branch is pruned only
when `UB` is strictly less than the best-so-far saving, so equal-total ties
are still explored and settled by the tie-break.

### Exact spread

`LargestRemainderAllocator.allocate(D, weights[])`, all in `long` arithmetic:

1. `N = Σ weights`. Each entry gets `floor(D × wᵢ / N)`.
2. The leftover `r = D − Σ floors` is between 0 and the entry count.
3. The `r` entries with the largest remainders (`D × wᵢ mod N`) get one extra
   unit each. Equal remainders go to the later entry.

1,000 over three equal lines gives 333, 333, 334. A line's refundable amount is
its net minus its share, so returning the 334 line refunds 666. The same
allocator spreads bundle and buy-X-get-Y savings (D3) and splits the stacked
order discount between rules (D9).

### Invariant guard

Before any result leaves the core, `InvariantGuard` checks that:
- line discounts sum to the total discount;
- the total equals gross minus discount;
- no unit appears in two non-stackable applications;
- no line goes below zero.

A violation throws, increments a metric and returns 500. A wrong price is
never returned.

### Trace reasons

| Reason | When |
|---|---|
| `APPLIED` | Rule is in the chosen solution; lists units and saving |
| `WORSE_TOTAL` | Rule matched, was eligible and not excluded by its group's choice, but is not in the chosen solution (D16) |
| `EXCLUSIVE_WITH:<rule>` | Another rule in its exclusivity group was chosen |
| `CONDITION_NOT_MET:<condition>` | For example, not the customer's Nth visit this month |
| `THRESHOLD_NOT_MET` | Gross subtotal below the order-level threshold |
| `INSUFFICIENT_UNITS` | Too few qualifying units to fill a bundle or buy X get Y (D12). A fillable offer that saves nothing is `WORSE_TOTAL` (D33) |
| `CUSTOMER_LIMIT_REACHED` | Once-per-30-days limit used or held by another redemption |

The trace also carries `version`, `engineVersion` and `searchTruncated`.
`applied` and `rejected` are each listed in rule-ID order, so 1,000 runs produce
identical bytes.
- Conditions are checked before limits.
- Applied order-level rules show `units: []` and their share of the order
  discount.
- Only rules indexed under the cart's SKUs and categories, plus the order-level
  rules, appear (D29).

Example:

```json
{"applied":[{"rule":"Y","saving":1600,"units":["shirt#1","shirt#2"]}],
 "engineVersion":"1.0.0","rejected":[{"reason":"WORSE_TOTAL","rule":"X"}],
 "searchTruncated":false,"version":12}
```

## Latency budget

Estimated p95 is 25 to 30 ms in the worst bounded case against the 50 ms
target, because rules never come from the database on the request path and the
search is capped by node count. These are estimates for Java 21 after JIT
warm-up; the load script replaces them with measured numbers.

| Stage | Typical (ms) | Bounded worst (ms) |
|---|---|---|
| HTTP + JSON parse and validation | 1 | 2 |
| Snapshot read + rule selection + component split | < 0.5 | 1 |
| Customer context read (one indexed query) | 1 | 3 |
| Search (branch-and-bound) | 0.1 to 3 | measured, not estimated: see "Measured" below |
| Spread, trace, canonical JSON, hash | < 0.5 | 1 |
| Quote insert (pooled connection) | 1 to 3 | 8 |
| **Total** | **about 4 to 9** | **about 30** |

At 200 requests per second and about 5 ms of CPU each, load is about one core
across two replicas.

**Plan to stay inside it.**
- k6 with 30-line carts, 500 rules, 200 rps for 5 minutes; p95 and p99 per
  endpoint.
- Warm up 60 s before measuring; G1 with a fixed 1 GB heap; HikariCP pool of
  20 per replica.
- A solver-node histogram, a truncated-search counter and a truncation rate,
  all in Prometheus.
- If p95 misses: profile with Java Flight Recorder. Then, in order of expected
  gain: lower the node budget, cache candidate lists per (version, SKU set),
  batch quote inserts through a bounded queue (only with a stated durability
  trade-off).

On a pathological cart where one component is very large, the node budget may
stop the search before the optimum. The answer is then still at least as good
as greedy, and is flagged `searchTruncated` in the trace.

### Measured (k6, 200 rps, 30-line carts, 500 rules, 60 s warm-up + 5 min)

All on one laptop: Docker VM with 16 CPUs and 7.9 GB, running 2 replicas,
Postgres, nginx, Prometheus and k6 together. Latency is per `POST /quotes`,
including its read and insert. The suboptimal column compares each truncated
answer with a 5,000,000-node reference, on the same carts (D58).

| Node budget | p95 | p99 | max | Truncated | Suboptimal (mean / worst gap, minor units) |
|---|---|---|---|---|---|
| 50,000 | 11.3 ms | 24.6 ms | 178 ms | 3.21% | 1.40% (10,042 / 72,369) |
| **250,000 (chosen)** | **12.8 ms** | **47.6 ms** | 573 ms | **1.17%** | **0.43% (9,203 / 69,058)** |
| 1,000,000 | 13.2 ms | 82.6 ms | 2,134 ms | 0.42% | 0.13% (7,646 / 45,408) |

- **The chosen budget** is the largest with p99 under 50 ms. The margin is
  thin: 2.4 ms.
- **What drives truncation:** the exclusivity-group choice. Heavy components
  have a median of 7 groups with 2+ rules, so 2,187 group combinations (D56).
- **The generated rule set is deliberately dense**, so real menus should
  truncate less.
- **Next-week fix:** Lagrangian relaxation of the exclusivity constraints, for
  a tighter group-level bound.

## Failure modes

| Failure | Effect without handling | Handling |
|---|---|---|
| Two branches redeem the same limited offer in the same second | Offer used twice | Single-row conditional upsert; the loser is re-priced without it and traced `CUSTOMER_LIMIT_REACHED` |
| Publish lands mid-request | Quote mixes v12 and v13 rules | The version is chosen once per request by the database and priced with one compiled object |
| `NOTIFY` lost, replica restarts, or replica clocks skewed | Replicas disagree on the version for a while | The database picks the version per request on its own clock (D43); a replica missing that version compiles it once (single-flight) |
| Invalid rule JSON published | Engine crashes at request time | Validate and compile before the publish transaction; a failing draft is rejected with errors and never becomes active |
| Replica killed mid-redemption (tested, D61) | Half-written claim or redemption; requests hang on the dead replica | One transaction for redemption + claims; rollback leaves nothing; client retries with the same key. nginx fails over within its 1 s connect timeout and bounds reads at 10 s; in-flight requests on the dead replica fail (0.03% in the chaos run) |
| Customer abandons after reserving | Offer locked forever | 10-minute reservation; an expired reservation can be taken by the next claim |
| Redeemed quote no longer reproduces (engine change, tampered row) | Customer charged a price they were never shown | Re-price on the stored basis must match `result_sha256`, else 409 `QUOTE_NOT_REPRODUCIBLE` before any claim (D51) |
| Payment confirmed after reservation expired | Offer confirmed against someone else's claim | Confirm updates only an unexpired reservation it holds; otherwise `409 RESERVATION_EXPIRED` |
| Pathological cart explodes the search | p95 breach, thread starvation | 250,000-node budget; never worse than greedy; `searchTruncated` traced and counted |
| Quote insert fails | Price returned with no audit record | Insert before responding; on failure return 503 with no quote ID |
| Replay after an engine code change | Old quote no longer reproduces | `engine_version` stored; replay reports a version mismatch explicitly rather than a silent difference |
| Database unavailable | All writes fail | Quotes and redemptions return 503 `DATABASE_UNAVAILABLE`; readiness probe fails so the load balancer drains the replica; no in-memory fallback that could break limits |
| Malformed or fractional money in a request | 12.5 silently truncated to 12 | Jackson rejects floats for integer fields, unknown fields and null primitives (400); semantic problems are 422 with every error listed (D39) |

## Testing strategy

| Layer | What it proves | Tools | Key cases |
|---|---|---|---|
| Unit | Each benefit, condition, allocator and tie-break is right in isolation | JUnit 5, AssertJ | Shirts and cap gives 3400; 1,000 over three lines gives 333, 333, 334; exclusivity picks the lower total; refund of the 334 line is 666 |
| Property-based | The optimiser, spread and order stage hold for thousands of random carts | jqwik | B&B returns the identical winner as brute force (same total, priority score, applications and units per rule) on carts up to 8 units; B&B never worse than greedy; line discounts sum to the total; final total non-decreasing in item-level net (D9); same cart gives the same bytes twice |
| Golden | Expected business answers | JUnit parameterised over JSON files in `harness/golden/` | The 40-cart pack with 9 greedy traps. Hand-computed totals, applied/rejected lists and line amounts, each also confirmed by brute force; for traps, greedy's worse total is asserted too (D34) |
| Architecture | The pure core stays pure | ArchUnit | `pricing.*` imports no Spring, JDBC, `java.time.Clock`, I/O, randomness, `now()` calls or hash-ordered collections (D32) |
| Integration | Real Postgres behaviour, not mocks | Testcontainers (Postgres 16), Spring Boot test | 200 parallel redemptions of one once-per-30-days offer by one customer: exactly 1 has it applied, and after confirming all 200 exactly 1 CONFIRMED claim, held by the winner (D17); a loser's re-priced order is its own quote and replays; expired reservation can be claimed again and the late confirm is 409; duplicate idempotency key (20 concurrent) returns one identical response; key reused for another quote is 409; confirm twice counts the visit once; expired quote re-priced under the version in force; crash after the claim leaves no redemption and no claim, and the retry wins; mid-load publish never mixes versions; every quote with `quoted_at >= effective_at` uses the new version and none before it; a version replaced within 2 s is never served; 50 concurrent quotes on a stale replica compile once; invalid rule set is 422 and changes nothing |
| System (harness) | The whole deployment under load and chaos | Docker Compose with 2 replicas, k6, invariant checker, ChaosRun | Mid-load publish with no mixed-version quote; 1,200 old quotes replay to equal hashes; p95 under 50 ms; 200 redemptions with one replica SIGKILLed and restarted mid-burst: exactly 1 winner, all confirmed; 200 quotes/s with a replica killed for 30 s: 0.03% failed, max 1.0 s, 8/8 invariants |

### Invariants checked on every harness run

1. Line discounts sum exactly to the quote's total discount, in minor units.
2. Total equals gross minus discount, and no line is negative.
3. Each once-per-30-days offer has at most one confirmed redemption per
   customer in any 30-day window.
4. Every quote's rules all belong to its recorded version.
   4b. Quotes of different versions never interleave in database time, so a
   publish switches every replica at one instant (D67).
5. Replaying a stored quote yields the same `result_sha256`.
6. Pricing the same cart 1,000 times yields one distinct trace.

## Deliberately left out

| Left out | Why | Remaining risk |
|---|---|---|
| CDC (Debezium, Kafka) | Version propagation uses LISTEN/NOTIFY plus polling; the quote table is already the audit log | None for correctness; analytics would need it later |
| Redis | The conditional upsert gives atomic claims with expiry in the database that already holds the truth | Claims add one database round trip per limited rule at redemption |
| Memoised DP solver | Branch-and-bound alone is exact and fast on small components (D5) | None; one algorithm to test and explain |
| Spend threshold on net subtotal | Keeps the item search and order stage independent | A customer can combine item discounts with a threshold met only before them |
| Distributed tracing | Metrics answer the latency question at this scope | Cross-service debugging is harder |
| Real payment provider, auth, tax | Outside the pricing problem | Mocked in the harness |

## Next week

In priority order (the README has the same list):

1. **Lagrangian relaxation of the exclusivity constraints,** for a group-level
   bound tight enough to prune most group combinations: the measured cause of
   truncation (D56, D58).
2. Candidate cache per (version, SKU set); net-subtotal thresholds as a rule
   option.
3. Outbox table for redemption events if downstream systems need them.
4. Asynchronous simulation for windows beyond 5,000 orders.
