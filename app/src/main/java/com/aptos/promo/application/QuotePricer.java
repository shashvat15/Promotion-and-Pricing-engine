package com.aptos.promo.application;

import com.aptos.promo.persistence.CustomerContextRepository;
import com.aptos.promo.persistence.CustomerContextRepository.QuoteInputs;
import com.aptos.promo.persistence.QuoteRepository;
import com.aptos.promo.persistence.StoredContext;
import com.aptos.promo.persistence.StoredQuote;
import com.aptos.promo.pricing.compile.CompiledRuleSet;
import com.aptos.promo.pricing.core.PricingEngine;
import com.aptos.promo.pricing.core.PricingOutcome;
import com.aptos.promo.pricing.core.PricingResult;
import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.model.CustomerContext;
import com.aptos.promo.registry.RuleRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Collections;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Prices a cart on a fixed basis and stores the result as a quote. Shared by quoting, replay and
 * redemption, so every price is produced and recorded the same way and can be replayed.
 */
@Component
public class QuotePricer {

    /**
     * Everything a price depends on apart from the cart's exclusions: version, cart, customer, time,
     * and the search node budget (a truncated answer depends on it, D57). {@code excluded} holds rules
     * already excluded on this basis (e.g. a re-priced quote's lost claims).
     */
    public record Basis(CompiledRuleSet rules, Cart cart, CustomerContext customer, Instant at, long nodeBudget,
                        SortedSet<String> excluded) {

        public Basis {
            excluded = Collections.unmodifiableSortedSet(new TreeSet<>(excluded));
        }

        /** The same basis with a different customer context, e.g. after a lost Nth-visit slot (D65). */
        public Basis withCustomer(CustomerContext changed) {
            return new Basis(rules, cart, changed, at, nodeBudget, excluded);
        }
    }

    private final CustomerContextRepository inputs;
    private final RuleRegistry registry;
    private final QuoteRepository quotes;
    private final PricingMetrics metrics;
    private final long configuredNodeBudget;

    public QuotePricer(CustomerContextRepository inputs, RuleRegistry registry, QuoteRepository quotes,
                       PricingMetrics metrics, @Value("${pricing.node-budget}") long configuredNodeBudget) {
        this.inputs = inputs;
        this.registry = registry;
        this.quotes = quotes;
        this.metrics = metrics;
        this.configuredNodeBudget = configuredNodeBudget;
    }

    /** A new basis: database now(), the version in force at that now() (D43), fresh context, today's budget. */
    public Basis fresh(Cart cart) {
        QuoteInputs in = inputs.read(cart.customerId());
        return new Basis(version(in.ruleSetVersion()), cart, in.customer(), in.now(), configuredNodeBudget, new TreeSet<>());
    }

    /** A stored quote's basis: its own version, context, time, node budget and exclusions, never today's. */
    public Basis of(StoredQuote q) {
        return new Basis(version(q.versionId()), q.cart(), q.context().toContext(), q.quotedAt(), q.nodeBudget(),
                q.context().excluded());
    }

    /** @param moreExcluded rules to leave out on top of the basis's own exclusions */
    public PricingOutcome price(Basis b, SortedSet<String> moreExcluded) {
        SortedSet<String> excluded = new TreeSet<>(b.excluded());
        excluded.addAll(moreExcluded);
        // The engine is a stateless function of its budget: one per call costs nothing and keeps the budget explicit.
        PricingOutcome outcome = new PricingEngine(b.nodeBudget()).price(b.rules(), b.cart(), b.customer(), b.at(), excluded);
        metrics.record(outcome);
        return outcome;
    }

    /** Stores a priced cart as a quote so it can be replayed; returns the new quote id. */
    public UUID store(Basis b, SortedSet<String> moreExcluded, PricingOutcome outcome) {
        SortedSet<String> excluded = new TreeSet<>(b.excluded());
        excluded.addAll(moreExcluded);
        PricingResult r = outcome.result();
        UUID quoteId = UUID.randomUUID();
        quotes.insert(new StoredQuote(quoteId, b.rules().versionId(), r.engineVersion(), b.nodeBudget(), b.at(),
                b.cart(), StoredContext.of(b.customer(), excluded), r.totalMinor(), r.discountMinor(), r.lines(),
                r.trace(), outcome.resultSha256()));
        return quoteId;
    }

    private CompiledRuleSet version(long versionId) {
        return registry.version(versionId)
                .orElseThrow(() -> new IllegalStateException("published version " + versionId + " is missing"));
    }
}
