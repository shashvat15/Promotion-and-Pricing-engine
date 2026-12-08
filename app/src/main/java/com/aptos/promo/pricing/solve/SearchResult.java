package com.aptos.promo.pricing.solve;

import java.util.Collections;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * The item-level answer for a whole cart.
 *
 * @param solution        chosen applications across all components; {@code truncated} if any component
 *                        ran out of node budget or any rule hit the candidate cap
 * @param nodes           search nodes used in total (for the solver-node histogram)
 * @param components      how many independent components the cart split into
 * @param cannotBeApplied ids of rules that had no possible application (traced INSUFFICIENT_UNITS)
 */
public record SearchResult(Solution solution, long nodes, int components, SortedSet<String> cannotBeApplied) {

    public SearchResult {
        cannotBeApplied = Collections.unmodifiableSortedSet(new TreeSet<>(cannotBeApplied));
    }
}
