package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.UnitPool;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Repeatedly applies the single biggest saving that still fits, until nothing fits.
 * Fast but not optimal: it can use up units that a better combination needed. It is the
 * baseline the optimiser must never lose to, and the optimiser's starting answer.
 */
public final class GreedySolver {

    /** Biggest saving first; ties by rule id, then by mix, so the result never varies. */
    static final Comparator<Application> BIGGEST_SAVING_FIRST =
            Comparator.comparingLong(Application::savingMinor).reversed()
                    .thenComparing(a -> a.rule().id())
                    .thenComparing(Application::consumed, Application.CONSUMPTION_ORDER.reversed());

    private GreedySolver() {
    }

    public static Solution solve(UnitPool pool, List<Application> candidates) {
        List<Application> ordered = new ArrayList<>(candidates);
        ordered.sort(BIGGEST_SAVING_FIRST);

        int[] remaining = pool.counts();
        Map<String, String> ruleOwningGroup = new TreeMap<>();
        List<Application> chosen = new ArrayList<>();
        long saving = 0;

        Application next;
        while ((next = firstThatFits(ordered, remaining, ruleOwningGroup)) != null) {
            for (int i = 0; i < remaining.length; i++) {
                remaining[i] -= next.consumed().get(i);
            }
            String group = next.rule().exclusivityGroup();
            if (group != null) {
                ruleOwningGroup.put(group, next.rule().id());
            }
            chosen.add(next);
            saving += next.savingMinor();
        }
        return new Solution(chosen, saving, false);
    }

    private static Application firstThatFits(List<Application> ordered, int[] remaining,
                                             Map<String, String> ruleOwningGroup) {
        for (Application a : ordered) {
            String group = a.rule().exclusivityGroup();
            // Once a rule is used, other rules in its exclusivity group are out for the whole cart.
            boolean groupFree = group == null
                    || ruleOwningGroup.getOrDefault(group, a.rule().id()).equals(a.rule().id());
            if (groupFree && a.fits(remaining)) {
                return a;
            }
        }
        return null;
    }
}
