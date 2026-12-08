package com.aptos.promo.application;

import com.aptos.promo.persistence.QuoteRepository;
import com.aptos.promo.persistence.StoredQuote;
import com.aptos.promo.pricing.core.PricingOutcome;
import com.aptos.promo.pricing.core.PricingResult;
import org.springframework.stereotype.Service;

import java.util.TreeSet;
import java.util.UUID;

@Service
public class ReplayService {

    private final QuoteRepository quotes;
    private final QuotePricer pricer;

    public ReplayService(QuoteRepository quotes, QuotePricer pricer) {
        this.quotes = quotes;
        this.pricer = pricer;
    }

    /** Re-prices on the quote's own basis (version, context, time, exclusions), never today's. */
    public Replay replay(UUID quoteId) {
        StoredQuote q = quotes.find(quoteId).orElseThrow(() -> new NotFoundException("quote " + quoteId + " not found"));
        PricingOutcome replayed = pricer.price(pricer.of(q), new TreeSet<>());
        PricingResult original = new PricingResult(q.versionId(), q.engineVersion(),
                q.totalMinor() + q.discountMinor(), q.discountMinor(), q.totalMinor(), q.lines(), q.trace());
        return new Replay(original, replayed.result(), q.resultSha256(), replayed.resultSha256(),
                q.resultSha256().equals(replayed.resultSha256()));
    }
}
