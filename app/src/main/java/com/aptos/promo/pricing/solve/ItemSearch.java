package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.UnitPool;

import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Item-level search for a whole cart: generate candidates, split into components, solve each
 * with branch-and-bound, and add the answers up.
 *
 * <p>The node budget is shared by the whole quote, not given to each component, so a cart
 * with many components still has the same worst-case cost. Components are solved in cart
 * order; once the budget is spent, later components keep their greedy answer.
 */
public final class ItemSearch {

    private ItemSearch() {
    }

    /** @param rules eligible item-level rules (conditions hold, limits free), in any order */
    public static SearchResult solve(UnitPool pool, List<Rule> rules, long nodeBudget) {
        SortedMap<String, List<Application>> candidatesByRule = new TreeMap<>();
        SortedSet<String> cannotBeApplied = new TreeSet<>();
        boolean capped = false;
        for (Rule rule : rules) {
            Candidates c = CandidateGenerator.generate(rule, pool);
            capped |= c.capped();
            if (!c.fillable()) {
                cannotBeApplied.add(rule.id());
            }
            if (!c.applications().isEmpty()) {
                candidatesByRule.put(rule.id(), c.applications());
            }
        }

        List<Component> components = ComponentSplitter.split(pool, candidatesByRule);
        List<Application> applications = new ArrayList<>();
        long saving = 0;
        long nodes = 0;
        boolean budgetHit = false;
        for (Component component : components) {
            BranchAndBoundSolver.Search s = BranchAndBoundSolver.solve(pool, component, nodeBudget - nodes);
            applications.addAll(s.solution().applications());
            saving += s.solution().savingMinor();
            nodes += s.nodes();
            budgetHit |= s.solution().truncated();
        }
        return new SearchResult(new Solution(applications, saving, budgetHit || capped), nodes, components.size(),
                budgetHit, capped, cannotBeApplied);
    }
}
