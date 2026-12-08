package com.aptos.promo.pricing.core;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.UnitPool;
import com.aptos.promo.pricing.money.LargestRemainderAllocator;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Turns the search's counts back into named units and per-line discounts.
 *
 * <p>Applications are taken in rule-id order; each takes the lowest-numbered free units of
 * each SKU, so the same solution always yields the same ids (shirt#1, shirt#2). A multi-unit
 * saving is spread over its units in proportion to unit price (D3), so returning any one of
 * them gives back its fair share.
 */
final class UnitAssigner {

    record AssignedApplication(Rule rule, List<String> units, long saving) {
    }

    record Assignment(long[] itemDiscountByEntry, List<AssignedApplication> applications) {
    }

    private static final Comparator<Application> ASSIGNMENT_ORDER =
            Comparator.<Application, String>comparing(a -> a.rule().id())
                    .thenComparing(Application::consumed, Application.CONSUMPTION_ORDER.reversed())
                    .thenComparing(Comparator.comparingLong(Application::savingMinor).reversed());

    private UnitAssigner() {
    }

    static Assignment assign(UnitPool pool, List<Application> chosen) {
        List<Application> ordered = new ArrayList<>(chosen);
        ordered.sort(ASSIGNMENT_ORDER);

        int[] usedSoFar = new int[pool.size()];
        long[] discountByEntry = new long[pool.size()];
        List<AssignedApplication> assigned = new ArrayList<>();
        for (Application a : ordered) {
            List<String> units = new ArrayList<>();
            List<Integer> entryOfUnit = new ArrayList<>();
            List<Long> prices = new ArrayList<>();
            for (int entry = 0; entry < pool.size(); entry++) {
                for (int k = 0; k < a.consumed().get(entry); k++) {
                    units.add(pool.get(entry).sku() + "#" + (++usedSoFar[entry]));
                    entryOfUnit.add(entry);
                    prices.add(pool.get(entry).unitPriceMinor());
                }
            }
            long[] shares = LargestRemainderAllocator.allocate(a.savingMinor(),
                    prices.stream().mapToLong(Long::longValue).toArray());
            for (int u = 0; u < shares.length; u++) {
                discountByEntry[entryOfUnit.get(u)] += shares[u];
            }
            assigned.add(new AssignedApplication(a.rule(), units, a.savingMinor()));
        }
        return new Assignment(discountByEntry, assigned);
    }
}
