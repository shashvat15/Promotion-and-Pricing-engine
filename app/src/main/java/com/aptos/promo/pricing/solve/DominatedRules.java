package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.FixedOff;
import com.aptos.promo.pricing.model.PercentOff;
import com.aptos.promo.pricing.model.Rule;

import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Exclusivity-group members that can never be the better choice, so the root need not try them.
 *
 * <p>Per-unit rule B dominates per-unit rule A in the same group when B covers every unit A covers,
 * saves at least as much on each, and on every unit where they save the same, B wins the leaf tie:
 * higher priority, or equal priority and smaller id. Any solution using A can then use B on the same
 * units instead and be at least as good on every tie-break step (D27), so dropping A keeps the
 * search exact. The relation is a strict order, so every group keeps at least one rule.
 */
final class DominatedRules {

    private DominatedRules() {
    }

    static SortedSet<String> in(Component component) {
        // rule id -> (pool entry -> per-unit saving); each per-unit rule has at most one candidate per entry
        SortedMap<String, SortedMap<Integer, Long>> savings = new TreeMap<>();
        SortedMap<String, Rule> rulesById = new TreeMap<>();
        for (Application a : component.candidates()) {
            Rule r = a.rule();
            if (r.exclusivityGroup() != null && isPerUnit(r)) {
                savings.computeIfAbsent(r.id(), id -> new TreeMap<>()).put(a.consumed().indexOf(1), a.savingMinor());
                rulesById.put(r.id(), r);
            }
        }
        List<Rule> rules = new ArrayList<>(rulesById.values());
        SortedSet<String> dominated = new TreeSet<>();
        for (Rule a : rules) {
            for (Rule b : rules) {
                if (a != b && a.exclusivityGroup().equals(b.exclusivityGroup())
                        && dominates(b, savings.get(b.id()), a, savings.get(a.id()))) {
                    dominated.add(a.id());
                    break;
                }
            }
        }
        return dominated;
    }

    private static boolean dominates(Rule b, SortedMap<Integer, Long> bSavings, Rule a, SortedMap<Integer, Long> aSavings) {
        boolean bWinsTies = b.priority() > a.priority() || (b.priority() == a.priority() && b.id().compareTo(a.id()) < 0);
        for (var e : aSavings.entrySet()) {
            Long bSaving = bSavings.get(e.getKey());
            if (bSaving == null || bSaving < e.getValue() || (bSaving.equals(e.getValue()) && !bWinsTies)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPerUnit(Rule r) {
        return r.benefit() instanceof PercentOff || r.benefit() instanceof FixedOff;
    }
}
