package com.aptos.promo.application;

import com.aptos.promo.pricing.core.PricingOutcome;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * What the search did, per pricing run, so a slow or truncated quote can be traced to its cause
 * in Prometheus without guessing: how many nodes, how many components, and which limit stopped it.
 */
@Component
public class PricingMetrics {

    private final DistributionSummary nodes;
    private final DistributionSummary components;
    private final Counter nodeBudgetHits;
    private final Counter candidateCapHits;

    public PricingMetrics(MeterRegistry meters) {
        // Explicit buckets read more clearly than generated ones; they bracket every budget measured in D58.
        this.nodes = DistributionSummary.builder("pricing.search.nodes")
                .description("Branch-and-bound nodes per pricing run")
                .serviceLevelObjectives(1, 10, 100, 1_000, 10_000, 50_000, 100_000, 250_000, 1_000_000)
                .register(meters);
        this.components = DistributionSummary.builder("pricing.search.components")
                .description("Independent components per cart")
                .serviceLevelObjectives(1, 2, 5, 10, 20, 30)
                .register(meters);
        this.nodeBudgetHits = Counter.builder("pricing.search.truncated").tag("reason", "node_budget")
                .description("Pricing runs whose search stopped before proving optimality").register(meters);
        this.candidateCapHits = Counter.builder("pricing.search.truncated").tag("reason", "candidate_cap")
                .description("Pricing runs whose search stopped before proving optimality").register(meters);
    }

    public void record(PricingOutcome outcome) {
        nodes.record(outcome.searchNodes());
        components.record(outcome.components());
        if (outcome.nodeBudgetHit()) {
            nodeBudgetHits.increment();
        }
        if (outcome.candidateCapHit()) {
            candidateCapHits.increment();
        }
    }
}
