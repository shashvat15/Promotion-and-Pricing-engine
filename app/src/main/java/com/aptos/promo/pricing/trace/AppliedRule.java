package com.aptos.promo.pricing.trace;

import java.util.List;

/**
 * A rule in the chosen solution: the units it discounted (empty for order-level rules) and
 * its saving in minor units. Trace format from the problem statement: {"rule","units","saving"}.
 */
public record AppliedRule(String rule, List<String> units, long saving) {

    public AppliedRule {
        units = List.copyOf(units);
    }
}
