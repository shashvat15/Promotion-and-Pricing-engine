package com.aptos.promo.pricing.model;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;

/** Holds when this order would be the customer's Nth confirmed order in the calendar month (IST). */
public record NthVisitInMonth(int n) implements Condition {

    public static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Kolkata");

    @Override
    public boolean holds(CustomerContext context, Instant quoteTime) {
        YearMonth month = YearMonth.from(quoteTime.atZone(BUSINESS_ZONE));
        // A context read for another month says nothing about this one: treat it as zero visits.
        int confirmedSoFar = month.equals(context.month()) ? context.confirmedOrdersThisMonth() : 0;
        return confirmedSoFar + 1 == n;
    }

    public String type() {
        return "NTH_VISIT_IN_MONTH";
    }
}
