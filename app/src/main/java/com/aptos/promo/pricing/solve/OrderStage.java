package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.OrderThreshold;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.money.LargestRemainderAllocator;
import com.aptos.promo.pricing.money.Rounding;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Order-level rules, applied after the item search (D9).
 *
 * <p>A rule qualifies when the gross subtotal reaches its threshold. Per exclusivity group the
 * best rule wins (a rule with no group is a group of its own); winners stack. The stacked
 * discount is rounded once: {@code round(net × Σbp / 10000) + Σfixed}, capped at net. Rounding
 * each percentage separately could let the total drop by a paisa when net rises, which would
 * break the argument that solving items first and the order stage second is exact.
 */
public final class OrderStage {

    private OrderStage() {
    }

    /**
     * @param eligible order rules whose conditions hold and whose limits are free
     * @param grossMinor   cart total before any discount; tested against thresholds
     * @param itemNetMinor cart total after item discounts; the discount is taken from this
     */
    public static OrderDiscount apply(List<Rule> eligible, long grossMinor, long itemNetMinor) {
        List<Rule> winners = bestPerGroup(eligible, grossMinor, itemNetMinor);
        if (winners.isEmpty() || itemNetMinor == 0) {
            return new OrderDiscount(0, new TreeMap<>());
        }

        long totalBasisPoints = 0;
        long totalFixed = 0;
        long[] individual = new long[winners.size()];
        for (int i = 0; i < winners.size(); i++) {
            OrderThreshold t = threshold(winners.get(i));
            totalBasisPoints += t.basisPoints();
            totalFixed = Math.addExact(totalFixed, t.amountMinor());
            individual[i] = Math.addExact(Rounding.percentOf(itemNetMinor, t.basisPoints()), t.amountMinor());
        }
        long discount = Math.min(itemNetMinor,
                Math.addExact(Rounding.percentOf(itemNetMinor, totalBasisPoints), totalFixed));

        // For the trace, split the one discount back to rules in proportion to what each would give alone.
        // If every rule alone rounds to zero (tiny net), split evenly instead.
        if (Arrays.stream(individual).sum() == 0) {
            Arrays.fill(individual, 1);
        }
        long[] shares = LargestRemainderAllocator.allocate(discount, individual);
        SortedMap<String, Long> byRule = new TreeMap<>();
        for (int i = 0; i < winners.size(); i++) {
            byRule.put(winners.get(i).id(), shares[i]);
        }
        return new OrderDiscount(discount, byRule);
    }

    /** Qualifying rules, one per group (best value, then higher priority, then smaller id), sorted by id. */
    private static List<Rule> bestPerGroup(List<Rule> eligible, long grossMinor, long netMinor) {
        // Ranks by the exact value net × bp + 10000 × fixed (scaled to stay an integer), not the rounded one.
        Comparator<Rule> better = Comparator.<Rule>comparingLong(r -> exactValue(r, netMinor)).reversed()
                .thenComparing(Comparator.comparingInt(Rule::priority).reversed())
                .thenComparing(Rule::id);

        Map<String, Rule> bestByGroup = new TreeMap<>();
        List<Rule> winners = new ArrayList<>();
        for (Rule r : eligible) {
            if (grossMinor < threshold(r).minGrossMinor()) {
                continue;
            }
            if (r.exclusivityGroup() == null) {
                winners.add(r);
            } else {
                bestByGroup.merge(r.exclusivityGroup(), r, (a, b) -> better.compare(a, b) <= 0 ? a : b);
            }
        }
        winners.addAll(bestByGroup.values());
        winners.sort(Comparator.comparing(Rule::id));
        return winners;
    }

    private static long exactValue(Rule r, long netMinor) {
        OrderThreshold t = threshold(r);
        return Math.addExact(Math.multiplyExact(netMinor, t.basisPoints()),
                Math.multiplyExact(t.amountMinor(), Rounding.BASIS_POINTS_PER_WHOLE));
    }

    private static OrderThreshold threshold(Rule r) {
        if (!(r.benefit() instanceof OrderThreshold t)) {
            throw new IllegalArgumentException("not an order-level rule: " + r.id());
        }
        return t;
    }
}
