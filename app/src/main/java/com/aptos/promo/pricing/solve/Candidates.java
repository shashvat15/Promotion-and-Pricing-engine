package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;

import java.util.List;

/**
 * Every way to apply one rule once, in a fixed order.
 *
 * @param capped true if enumeration stopped at {@link CandidateGenerator#MAX_CANDIDATES_PER_RULE};
 *               the search result is then flagged {@code searchTruncated}
 */
public record Candidates(List<Application> applications, boolean capped) {

    public Candidates {
        applications = List.copyOf(applications);
    }
}
