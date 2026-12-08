package com.aptos.promo.pricing.core;

/**
 * A priced cart plus what the shell needs around it.
 *
 * @param canonicalJson the result in canonical form (sorted keys)
 * @param resultSha256  SHA-256 of {@code canonicalJson}; replay must reproduce it
 * @param searchNodes   nodes the search used, for the solver-node histogram (not part of the result)
 */
public record PricingOutcome(PricingResult result, String canonicalJson, String resultSha256, long searchNodes) {
}
