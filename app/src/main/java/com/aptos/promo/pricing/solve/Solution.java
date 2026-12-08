package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;

import java.util.List;

/**
 * The applications a solver chose (an application may appear more than once, e.g. a
 * per-unit rule on three shirts) and their total saving.
 *
 * @param truncated true if the search stopped at a budget or cap before proving this optimal
 */
public record Solution(List<Application> applications, long savingMinor, boolean truncated) {

    public Solution {
        applications = List.copyOf(applications);
    }
}
