package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.Rule;

import java.util.List;

/**
 * Part of the cart that no rule links to any other part: its pool entries, the rules
 * that can use them (sorted by id) and those rules' candidates. Solved independently.
 */
public record Component(List<Integer> entries, List<Rule> rules, List<Application> candidates) {

    public Component {
        entries = List.copyOf(entries);
        rules = List.copyOf(rules);
        candidates = List.copyOf(candidates);
    }
}
