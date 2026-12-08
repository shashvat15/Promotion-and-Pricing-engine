package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.UnitPool;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Test oracle: tries every disjoint packing of applications, with no bound, no
 * components and no per-unit shortcut. Exponential, so only for tiny carts (≤ 8 units).
 * Never used on the request path.
 */
public final class BruteForceSolver {

    private final List<Application> candidates;
    private final int[] remaining;
    private final List<Application> chosen = new ArrayList<>();
    private final Map<String, String> ruleOwningGroup = new TreeMap<>();
    private long saving;
    private Solution best;

    private BruteForceSolver(UnitPool pool, List<Application> candidates) {
        this.candidates = candidates;
        this.remaining = pool.counts();
    }

    public static Solution solve(UnitPool pool, List<Application> candidates) {
        BruteForceSolver s = new BruteForceSolver(pool, candidates);
        s.best = new Solution(List.of(), 0, false);
        s.search();
        return s.best;
    }

    /** Settle the first unit still free: leave it at full price, or start any application that uses it. */
    private void search() {
        int unit = firstFreeEntry();
        if (unit < 0) {
            Solution here = new Solution(chosen, saving, false);
            if (SolutionOrder.compare(here, best) > 0) {
                best = here;
            }
            return;
        }

        remaining[unit]--;            // option 1: this unit pays full price
        search();
        remaining[unit]++;

        for (Application a : candidates) {   // option 2: some application uses it
            if (a.consumed().get(unit) > 0 && a.fits(remaining) && groupAllows(a)) {
                apply(a, +1);
                search();
                apply(a, -1);
            }
        }
    }

    private int firstFreeEntry() {
        for (int i = 0; i < remaining.length; i++) {
            if (remaining[i] > 0) {
                return i;
            }
        }
        return -1;
    }

    private boolean groupAllows(Application a) {
        String group = a.rule().exclusivityGroup();
        return group == null || ruleOwningGroup.getOrDefault(group, a.rule().id()).equals(a.rule().id());
    }

    private void apply(Application a, int sign) {
        for (int i = 0; i < remaining.length; i++) {
            remaining[i] -= sign * a.consumed().get(i);
        }
        saving += sign * a.savingMinor();
        String group = a.rule().exclusivityGroup();
        if (sign > 0) {
            chosen.add(a);
            if (group != null) {
                ruleOwningGroup.putIfAbsent(group, a.rule().id());
            }
        } else {
            chosen.remove(chosen.size() - 1);
            if (group != null && chosen.stream().noneMatch(c -> c.rule().id().equals(a.rule().id()))) {
                ruleOwningGroup.remove(group);
            }
        }
    }
}
