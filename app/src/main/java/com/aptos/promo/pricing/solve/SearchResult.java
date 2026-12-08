package com.aptos.promo.pricing.solve;

/**
 * The item-level answer for a whole cart.
 *
 * @param solution   chosen applications across all components; {@code truncated} if any component
 *                   ran out of node budget or any rule hit the candidate cap
 * @param nodes      search nodes used in total (for the solver-node histogram)
 * @param components how many independent components the cart split into
 */
public record SearchResult(Solution solution, long nodes, int components) {
}
