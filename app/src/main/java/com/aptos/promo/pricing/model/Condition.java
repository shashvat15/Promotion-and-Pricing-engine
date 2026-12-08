package com.aptos.promo.pricing.model;

import java.time.Instant;

/** When a rule is allowed. {@code quoteTime} is passed in: the core never reads a clock. */
public sealed interface Condition permits NthVisitInMonth {

    boolean holds(CustomerContext context, Instant quoteTime);

    /** The type name used in rule JSON and in the CONDITION_NOT_MET trace reason. */
    String type();
}
