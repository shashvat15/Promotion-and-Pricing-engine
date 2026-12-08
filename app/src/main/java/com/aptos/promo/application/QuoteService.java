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
import com.aptos.promo.registry.RuleRegistry;
import org.springframework.stereotype.Service;

import java.util.TreeSet;
import java.util.UUID;

/**
 * POST /quotes. Read-only for the customer: nothing is claimed. Cost: one read (version in force,
 * database time, customer context) and one insert (the quote). Rules come from memory.
 */
@Service
public class QuoteService {

    private final CustomerContextRepository inputs;
    private final RuleRegistry registry;
    private final QuoteRepository quotes;
    private final PricingEngine engine;

    public QuoteService(CustomerContextRepository inputs, RuleRegistry registry, QuoteRepository quotes,
                        PricingEngine engine) {
        this.inputs = inputs;
        this.registry = registry;
        this.quotes = quotes;
        this.engine = engine;
    }

    public QuotedCart quote(Cart cart) {
        // The database decides the version and the time; every replica gets the same answer (D43).
        QuoteInputs in = inputs.read(cart.customerId());
        CompiledRuleSet rules = registry.version(in.ruleSetVersion())
                .orElseThrow(() -> new IllegalStateException("version in force " + in.ruleSetVersion() + " is not published"));

        PricingOutcome outcome = engine.price(rules, cart, in.customer(), in.now(), new TreeSet<>());
        PricingResult r = outcome.result();

        // Stored before the response goes out: a price is never returned without its audit record.
        UUID quoteId = UUID.randomUUID();
        quotes.insert(new StoredQuote(quoteId, rules.versionId(), r.engineVersion(), in.now(), cart,
                StoredContext.of(in.customer(), new TreeSet<>()), r.totalMinor(), r.discountMinor(), r.lines(), r.trace(),
                outcome.resultSha256()));
        return new QuotedCart(quoteId, r);
    }
}
