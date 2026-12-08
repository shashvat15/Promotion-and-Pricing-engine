package com.aptos.promo.persistence;

import com.aptos.promo.pricing.model.CustomerContext;

import java.time.YearMonth;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * The customer_context column: what the customer looked like to pricing at quote time, plus rules
 * excluded after a lost limit claim (D4) and visit slots taken by other orders (D65). Replay prices
 * with exactly this. Quotes stored before D65 have no takenVisitSlots; that reads as none taken.
 */
public record StoredContext(String month, int confirmedOrdersThisMonth, List<String> usedLimitKeys,
                            List<String> excludedRuleIds, List<Integer> takenVisitSlots) {

    public StoredContext {
        takenVisitSlots = takenVisitSlots == null ? List.of() : List.copyOf(takenVisitSlots);
    }

    public static StoredContext of(CustomerContext ctx, SortedSet<String> excludedRuleIds) {
        return new StoredContext(ctx.month().toString(), ctx.confirmedOrdersThisMonth(),
                List.copyOf(ctx.usedLimitKeys()), List.copyOf(excludedRuleIds), List.copyOf(ctx.takenVisitSlots()));
    }

    public CustomerContext toContext() {
        return new CustomerContext(YearMonth.parse(month), confirmedOrdersThisMonth, new TreeSet<>(usedLimitKeys),
                new TreeSet<>(takenVisitSlots));
    }

    public SortedSet<String> excluded() {
        return new TreeSet<>(excludedRuleIds);
    }
}
