package com.aptos.promo.application;

import com.aptos.promo.persistence.QuoteRepository;
import com.aptos.promo.persistence.StoredQuote;
import com.aptos.promo.pricing.compile.CompiledRuleSet;
import com.aptos.promo.pricing.core.PricingEngine;
import com.aptos.promo.pricing.core.PricingOutcome;
import com.aptos.promo.pricing.core.PricingResult;
import com.aptos.promo.registry.RuleRegistry;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class ReplayService {

    private final QuoteRepository quotes;
    private final RuleRegistry registry;
    private final PricingEngine engine;

    public ReplayService(QuoteRepository quotes, RuleRegistry registry, PricingEngine engine) {
        this.quotes = quotes;
        this.registry = registry;
        this.engine = engine;
    }

    public Replay replay(UUID quoteId) {
        StoredQuote q = quotes.find(quoteId).orElseThrow(() -> new NotFoundException("quote " + quoteId + " not found"));
        // The quote's own version, never the active one: replay answers "why was this price charged then".
        CompiledRuleSet rules = registry.version(q.versionId())
                .orElseThrow(() -> new IllegalStateException("published version " + q.versionId() + " is missing"));

        PricingOutcome replayed = engine.price(rules, q.cart(), q.context().toContext(), q.quotedAt(),
                q.context().excluded());
        PricingResult original = new PricingResult(q.versionId(), q.engineVersion(),
                q.totalMinor() + q.discountMinor(), q.discountMinor(), q.totalMinor(), q.lines(), q.trace());
        return new Replay(original, replayed.result(), q.resultSha256(), replayed.resultSha256(),
                q.resultSha256().equals(replayed.resultSha256()));
    }
}
