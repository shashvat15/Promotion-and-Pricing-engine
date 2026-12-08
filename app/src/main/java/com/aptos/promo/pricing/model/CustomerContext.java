package com.aptos.promo.pricing.model;

import java.time.YearMonth;
import java.util.SortedSet;
import java.util.Collections;
import java.util.TreeSet;

/**
 * Everything about the customer that pricing depends on, read once per quote and stored
 * with it so a replay sees exactly the same inputs.
 *
 * @param month                    the month (Asia/Kolkata) the visit count belongs to
 * @param confirmedOrdersThisMonth confirmed orders already placed in {@code month}
 * @param usedLimitKeys            limit keys the customer cannot use right now
 */
public record CustomerContext(YearMonth month, int confirmedOrdersThisMonth, SortedSet<String> usedLimitKeys) {

    public CustomerContext {
        usedLimitKeys = Collections.unmodifiableSortedSet(new TreeSet<>(usedLimitKeys));
    }
}
