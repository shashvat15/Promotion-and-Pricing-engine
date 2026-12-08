package com.aptos.promo.application;

import com.aptos.promo.pricing.core.PricingOutcome;
import com.aptos.promo.pricing.model.Cart;
import org.springframework.stereotype.Service;

import java.util.TreeSet;
import java.util.UUID;

/**
 * POST /quotes. Read-only for the customer: nothing is claimed. Cost: one read (database now(),
 * version in force, customer context) and one insert (the quote). Rules come from memory.
 */
@Service
public class QuoteService {

    private final QuotePricer pricer;

    public QuoteService(QuotePricer pricer) {
        this.pricer = pricer;
    }

    public QuotedCart quote(Cart cart) {
        QuotePricer.Basis basis = pricer.fresh(cart);
        PricingOutcome outcome = pricer.price(basis, new TreeSet<>());
        // Stored before the response goes out: a price is never returned without its audit record.
        UUID quoteId = pricer.store(basis, new TreeSet<>(), outcome);
        return new QuotedCart(quoteId, outcome.result());
    }
}
