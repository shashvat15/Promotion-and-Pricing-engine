package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;

import java.util.List;

/**
 * Every way to apply one rule once, in a fixed order.
 *
 * @param fillable false if the cart has too few qualifying units to apply the rule at all
 *                 (traced INSUFFICIENT_UNITS); true but no applications means it fits but
 *                 saves nothing, e.g. a bundle dearer than its parts (traced WORSE_TOTAL)
 * @param capped   true if enumeration stopped at {@link CandidateGenerator#MAX_CANDIDATES_PER_RULE};
 *                 the search result is then flagged {@code searchTruncated}
 */
public record Candidates(List<Application> applications, boolean fillable, boolean capped) {

    public Candidates {
        applications = List.copyOf(applications);
    }
}
