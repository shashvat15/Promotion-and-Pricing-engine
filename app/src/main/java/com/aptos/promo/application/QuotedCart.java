package com.aptos.promo.application;

import com.aptos.promo.pricing.core.PricingResult;

import java.util.UUID;

/** A stored quote: its id and the result it was stored with. */
public record QuotedCart(UUID quoteId, PricingResult result) {
}
