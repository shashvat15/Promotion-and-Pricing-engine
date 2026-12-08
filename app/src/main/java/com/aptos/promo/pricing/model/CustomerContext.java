package com.aptos.promo.pricing.model;

import java.time.YearMonth;
import java.util.Collections;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * Everything about the customer that pricing depends on, read once per quote and stored
 * with it so a replay sees exactly the same inputs.
 *
 * @param month                    the month (Asia/Kolkata) the visit count belongs to
 * @param confirmedOrdersThisMonth confirmed orders already placed in {@code month}
 * @param usedLimitKeys            limit keys the customer cannot use right now
 * @param takenVisitSlots          Nth-visit positions in {@code month} that another order holds or has
 *                                 taken (D65): an Nth-visit rule for a taken n does not hold
 */
public record CustomerContext(YearMonth month, int confirmedOrdersThisMonth, SortedSet<String> usedLimitKeys,
                              SortedSet<Integer> takenVisitSlots) {

    public CustomerContext {
        usedLimitKeys = Collections.unmodifiableSortedSet(new TreeSet<>(usedLimitKeys));
        takenVisitSlots = Collections.unmodifiableSortedSet(new TreeSet<>(takenVisitSlots));
    }

    /** A customer with no visit slots taken (the common case). */
    public CustomerContext(YearMonth month, int confirmedOrdersThisMonth, SortedSet<String> usedLimitKeys) {
        this(month, confirmedOrdersThisMonth, usedLimitKeys, new TreeSet<>());
    }

    public CustomerContext withTakenVisitSlots(Set<Integer> slots) {
        return new CustomerContext(month, confirmedOrdersThisMonth, usedLimitKeys, new TreeSet<>(slots));
    }
}
