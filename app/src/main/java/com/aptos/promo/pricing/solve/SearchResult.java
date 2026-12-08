package com.aptos.promo.pricing.solve;

import java.util.Collections;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * The item-level answer for a whole cart.
 *
 * @param solution         chosen applications across all components; {@code truncated} if either limit below was hit
 * @param nodes            search nodes used in total (for the solver-node histogram)
 * @param components       how many independent components the cart split into
 * @param nodeBudgetHit    the search stopped at the node budget before proving optimality
 * @param candidateCapHit  a rule had more mixes than the candidate cap (D21), so some were never considered
 * @param cannotBeApplied  ids of rules that had no possible application (traced INSUFFICIENT_UNITS)
 */
public record SearchResult(Solution solution, long nodes, int components, boolean nodeBudgetHit,
                           boolean candidateCapHit, SortedSet<String> cannotBeApplied) {

    public SearchResult {
        cannotBeApplied = Collections.unmodifiableSortedSet(new TreeSet<>(cannotBeApplied));
    }
}
