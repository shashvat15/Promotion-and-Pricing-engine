# Golden pack

40 carts with hand-computed expected prices. `app/src/test/.../golden/GoldenPackTest` runs all of
them (`cd app && ./mvnw test -Dtest=GoldenPackTest`) and checks each three ways:

1. the engine produces exactly the `expected` total, `applied` list, `rejected` list and any `lines`;
2. the brute-force oracle agrees the total is the optimum;
3. for carts marked `greedyIsWrong`, greedy produces `greedyTotalMinor` and it is strictly worse.

| Files | What they cover |
|---|---|
| 01–08 | Each item benefit: percent (half-up per unit), fixed (capped), buy X get Y, bundle, bundle dearer than parts |
| 09–13, 19, 27, 28 | Order stage: threshold on gross / discount on net, cap at net, exact 333/333/334 spread, single rounding of stacked percentages, group winner |
| 14–17, 29 | Nth visit (incl. IST month boundary), once-per-30-days limit used, lost claim excluded |
| 18, 20, 21, 25 | Exclusivity and the tie-break (priority per discounted unit, smaller rule id, unit preference) |
| 22–24, 26, 30, 31 | Components, insufficient units, repeated bundles, rounding, multi-slot bundle, rules outside the cart |
| 32–40 | **Greedy traps**: the optimum is better than taking the biggest single saving first |

## File format

```json
{"description": "...",
 "greedyIsWrong": true,                       // optional
 "quoteTime": "2026-12-08T10:00:00Z",         // optional, default shown
 "context": {"month": "2026-12", "confirmedOrdersThisMonth": 0, "usedLimitKeys": []},  // optional
 "excludedRuleIds": [],                       // optional: rules whose claim was lost
 "ruleSet": {"rules": [ ...same JSON as POST /rule-sets... ]},
 "cart": {"lines": [{"sku": "shirt", "category": "shirts", "unitPriceMinor": 2000, "quantity": 2}]},
 "expected": {"totalMinor": 3400, "greedyTotalMinor": 4000,
              "applied":  [{"rule": "Y", "saving": 1600, "units": ["shirt#1", "shirt#2"]}],
              "rejected": [{"rule": "X", "reason": "WORSE_TOTAL"}],
              "lines":    [{"sku": "shirt", "itemDiscountMinor": 1600, "orderDiscountShareMinor": 0}]}}
```

`applied` and `rejected` are compared exactly (sorted by rule id). `units` and `lines` are checked when given.
