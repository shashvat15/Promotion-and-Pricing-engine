package com.aptos.promo.pricing.core;

/**
 * A priced cart plus what the shell needs around it. Only {@code result} is hashed and replayed;
 * the search statistics are for metrics and do not affect the price's identity.
 *
 * @param canonicalJson   the result in canonical form (sorted keys)
 * @param resultSha256    SHA-256 of {@code canonicalJson}; replay must reproduce it
 * @param searchNodes     nodes the search used
 * @param components      independent components the cart split into
 * @param nodeBudgetHit   the search stopped at the node budget
 * @param candidateCapHit a rule hit the candidate cap (D21)
 */
public record PricingOutcome(PricingResult result, String canonicalJson, String resultSha256, long searchNodes,
                             int components, boolean nodeBudgetHit, boolean candidateCapHit) {
}
