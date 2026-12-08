package com.aptos.promo.application;

import com.aptos.promo.pricing.core.PricingResult;

/**
 * GET /quotes/{id}/replay. {@code original} is what was stored; {@code replayed} is the same cart
 * priced again under the same version, context and quote time. Each carries its engineVersion,
 * so a difference caused by an engine upgrade is visible, not silent.
 */
public record Replay(PricingResult original, PricingResult replayed, String originalHash, String replayedHash,
                     boolean match) {
}
