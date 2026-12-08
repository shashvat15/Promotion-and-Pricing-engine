package com.aptos.promo.pricing.model;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;

/** Holds when this order would be the customer's Nth confirmed order in the calendar month (IST) and slot n is free. */
public record NthVisitInMonth(int n) implements Condition {

    public static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Kolkata");

    @Override
    public boolean holds(CustomerContext context, Instant quoteTime) {
        YearMonth month = YearMonth.from(quoteTime.atZone(BUSINESS_ZONE));
        // A context read for another month says nothing about this one: treat it as zero visits.
        int confirmedSoFar = month.equals(context.month()) ? context.confirmedOrdersThisMonth() : 0;
        // A slot another order holds or has taken (D65) means this order cannot be the Nth visit.
        boolean slotTaken = month.equals(context.month()) && context.takenVisitSlots().contains(n);
        return confirmedSoFar + 1 == n && !slotTaken;
    }

    public String type() {
        return "NTH_VISIT_IN_MONTH";
    }
}
