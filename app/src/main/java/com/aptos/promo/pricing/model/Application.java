package com.aptos.promo.pricing.model;

import java.util.Comparator;
import java.util.List;

/**
 * One concrete way to apply a rule once: how many units of each pool entry it uses
 * ({@code consumed.get(i)} units of pool entry i) and what it saves.
 */
public record Application(Rule rule, List<Integer> consumed, long savingMinor) {

    /** Compares consumption vectors element by element; used wherever a stable order is needed. */
    public static final Comparator<List<Integer>> CONSUMPTION_ORDER = (a, b) -> {
        for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
            int c = Integer.compare(a.get(i), b.get(i));
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(a.size(), b.size());
    };

    public Application {
        consumed = List.copyOf(consumed);
    }

    public int unitCount() {
        return consumed.stream().mapToInt(Integer::intValue).sum();
    }

    public boolean fits(int[] remaining) {
        for (int i = 0; i < remaining.length; i++) {
            if (consumed.get(i) > remaining[i]) {
                return false;
            }
        }
        return true;
    }
}
