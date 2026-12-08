package com.aptos.promo.pricing.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.YearMonth;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

class NthVisitInMonthTest {

    private static CustomerContext visits(YearMonth month, int confirmed) {
        return new CustomerContext(month, confirmed, new TreeSet<>());
    }

    @Test
    void holdsOnlyWhenThisOrderIsTheNthConfirmedOrderOfTheMonth() {
        CustomerContext twoSoFar = visits(YearMonth.of(2026, 12), 2);
        Instant midDecember = Instant.parse("2026-12-15T10:00:00Z");

        assertThat(new NthVisitInMonth(3).holds(twoSoFar, midDecember)).isTrue();
        assertThat(new NthVisitInMonth(2).holds(twoSoFar, midDecember)).isFalse();
        assertThat(new NthVisitInMonth(4).holds(twoSoFar, midDecember)).isFalse();
    }

    @Test
    void aVisitSlotTakenByAnotherOrderMeansThisOrderIsNotTheNthVisit() {
        CustomerContext twoSoFar = visits(YearMonth.of(2026, 12), 2);
        Instant midDecember = Instant.parse("2026-12-15T10:00:00Z");

        // Visit 3 would hold, but another in-flight order holds slot 3 (D65).
        assertThat(new NthVisitInMonth(3).holds(twoSoFar.withTakenVisitSlots(java.util.Set.of(3)), midDecember)).isFalse();
        assertThat(new NthVisitInMonth(3).holds(twoSoFar.withTakenVisitSlots(java.util.Set.of(4)), midDecember)).isTrue();
    }

    @Test
    void monthIsDecidedInIndianTimeNotUtc() {
        // 19:00 UTC on 30 Nov is 00:30 on 1 Dec in Asia/Kolkata: a December visit.
        Instant earlyDecemberIst = Instant.parse("2026-11-30T19:00:00Z");
        CustomerContext fiveInNovember = visits(YearMonth.of(2026, 11), 5);

        // The November count does not carry into December, so this is visit 1.
        assertThat(new NthVisitInMonth(1).holds(fiveInNovember, earlyDecemberIst)).isTrue();
        assertThat(new NthVisitInMonth(6).holds(fiveInNovember, earlyDecemberIst)).isFalse();
    }
}
