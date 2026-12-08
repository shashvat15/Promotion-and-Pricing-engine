package com.aptos.promo.pricing.trace;

import java.util.List;

/**
 * Why the cart got its price. Both lists are sorted by rule id, so the same inputs always give
 * the same bytes. Extends the problem statement's format with engineVersion and searchTruncated.
 */
public record Trace(List<AppliedRule> applied, List<RejectedRule> rejected, long version,
                    String engineVersion, boolean searchTruncated) {

    public Trace {
        applied = List.copyOf(applied);
        rejected = List.copyOf(rejected);
    }
}
