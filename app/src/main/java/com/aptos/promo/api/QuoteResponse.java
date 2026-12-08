package com.aptos.promo.api;

import com.aptos.promo.application.QuotedCart;
import com.aptos.promo.pricing.core.LineResult;
import com.aptos.promo.pricing.core.PricingResult;
import com.aptos.promo.pricing.trace.Trace;

import java.util.List;
import java.util.UUID;

public record QuoteResponse(UUID quoteId, long version, long grossMinor, long discountMinor, long totalMinor,
                            List<LineResult> lines, Trace trace) {

    static QuoteResponse of(QuotedCart q) {
        PricingResult r = q.result();
        return new QuoteResponse(q.quoteId(), r.version(), r.grossMinor(), r.discountMinor(), r.totalMinor(),
                r.lines(), r.trace());
    }
}
