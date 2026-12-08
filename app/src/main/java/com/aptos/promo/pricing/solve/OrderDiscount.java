package com.aptos.promo.pricing.solve;

import java.util.Collections;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The order-level discount and how it splits across the applied order rules.
 *
 * @param byRule applied rule id -> its share; shares sum exactly to {@code totalMinor}
 */
public record OrderDiscount(long totalMinor, SortedMap<String, Long> byRule) {

    public OrderDiscount {
        byRule = Collections.unmodifiableSortedMap(new TreeMap<>(byRule));
    }
}
