package com.aptos.promo.pricing.core;

import com.aptos.promo.pricing.trace.Trace;

import java.util.List;

/** Everything the price depends on and explains; this is what is hashed and replayed. Lines are in cart order. */
public record PricingResult(long version, String engineVersion, long grossMinor, long discountMinor,
                            long totalMinor, List<LineResult> lines, Trace trace) {

    public PricingResult {
        lines = List.copyOf(lines);
    }
}
