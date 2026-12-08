package com.aptos.promo.persistence;

import com.aptos.promo.pricing.model.CustomerContext;

import java.time.YearMonth;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * The customer_context column: what the customer looked like to pricing at quote time,
 * plus rules excluded after a lost limit claim (D4). Replay prices with exactly this.
 */
public record StoredContext(String month, int confirmedOrdersThisMonth, List<String> usedLimitKeys,
                            List<String> excludedRuleIds) {

    public static StoredContext of(CustomerContext ctx, SortedSet<String> excludedRuleIds) {
        return new StoredContext(ctx.month().toString(), ctx.confirmedOrdersThisMonth(),
                List.copyOf(ctx.usedLimitKeys()), List.copyOf(excludedRuleIds));
    }

    public CustomerContext toContext() {
        return new CustomerContext(YearMonth.parse(month), confirmedOrdersThisMonth, new TreeSet<>(usedLimitKeys));
    }

    public SortedSet<String> excluded() {
        return new TreeSet<>(excludedRuleIds);
    }
}
