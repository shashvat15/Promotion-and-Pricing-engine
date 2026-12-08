package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.FixedOff;
import com.aptos.promo.pricing.model.PercentOff;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.UnitPool;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Exact best-price search for one component.
 *
 * <ol>
 *   <li>Start from the greedy answer, so the result is never worse than greedy.</li>
 *   <li>Decide every exclusivity group with 2+ rules here (D10), one group per tree level, best
 *       bound first; dominated members are never tried (D56).</li>
 *   <li>Branch on how many times each multi-unit application (bundle, buy X get Y) is used.</li>
 *   <li>At a leaf, each leftover unit takes its best per-unit rule. That is exact: per-unit
 *       rules use one unit each, so once groups are fixed they cannot get in each other's way.</li>
 *   <li>Prune a branch only if its optimistic bound is strictly below the best saving so far,
 *       so equal-saving alternatives still reach the tie-break.</li>
 * </ol>
 * The search stops after {@code nodeBudget} nodes, never after a time limit, so the same cart
 * always stops at the same point and gives the same answer.
 */
public final class BranchAndBoundSolver {

    /** Chosen from the measured budget-vs-optimality curve (D58); configurable as pricing.node-budget. */
    public static final long DEFAULT_NODE_BUDGET = 250_000;

    public record Search(Solution solution, long nodes) {
    }

    private final UnitPool pool;
    private final Component component;
    private final long nodeBudget;
    private long nodes;
    private boolean outOfBudget;
    private Solution best;
    private List<List<String>> groups;

    // Per group choice: the active multi-unit applications, best per-unit rule per entry, bounds.
    private List<Application> multi;
    private Application[] perUnitBest;
    private long[][] boundRatio;     // [i][entry]: best ceil(saving / units) among multi[i..] and per-unit
    private int[] remaining;
    private final List<Application> chosen = new ArrayList<>();
    private long saving;

    private BranchAndBoundSolver(UnitPool pool, Component component, long nodeBudget) {
        this.pool = pool;
        this.component = component;
        this.nodeBudget = nodeBudget;
    }

    public static Search solve(UnitPool pool, Component component, long nodeBudget) {
        BranchAndBoundSolver s = new BranchAndBoundSolver(pool, component, nodeBudget);
        s.best = GreedySolver.solve(pool, component.candidates());
        // Dominated group members are never the better choice, so they start switched off.
        Set<String> dominated = DominatedRules.in(component);
        s.groups = groupsWithChoice(component.rules(), dominated);
        s.decideGroup(0, new TreeSet<>(dominated));
        Solution result = new Solution(s.best.applications(), s.best.savingMinor(), s.outOfBudget);
        return new Search(result, s.nodes);
    }

    /**
     * Exclusivity groups are decided one at a time, as levels of the search tree. Each option (one of
     * the group's rules, or none) gets an optimistic bound in which every later group is still relaxed
     * (all its rules allowed), which can only overestimate. Options are tried best bound first, and
     * once an option's bound is below the best saving so far, it and every remaining option are cut
     * together with all the combinations beneath them.
     */
    private void decideGroup(int g, Set<String> off) {
        if (g == groups.size()) {
            searchWithInactive(off);
            return;
        }
        List<String> group = groups.get(g);
        List<Set<String>> options = new ArrayList<>();
        for (int choice = 0; choice <= group.size(); choice++) {   // choice == size means "none of this group"
            Set<String> option = new TreeSet<>(off);
            for (int r = 0; r < group.size(); r++) {
                if (r != choice) {
                    option.add(group.get(r));
                }
            }
            options.add(option);
        }
        long[] bounds = options.stream().mapToLong(this::relaxedBound).toArray();
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < options.size(); i++) {
            order.add(i);
        }
        order.sort((x, y) -> Long.compare(bounds[y], bounds[x]));   // stable: equal bounds keep rule-id order
        for (int i : order) {
            if (nodes == nodeBudget) {
                outOfBudget = true;
                return;
            }
            nodes++;
            if (bounds[i] < best.savingMinor()) {
                return;   // sorted best first, so every remaining option is below the incumbent too
            }
            decideGroup(g + 1, options.get(i));
            if (outOfBudget) {
                return;
            }
        }
    }

    /** Groups with 2+ choosable rules (D10), each a list of rule ids, in group-name order. */
    private static List<List<String>> groupsWithChoice(List<Rule> rules, Set<String> dominated) {
        java.util.SortedMap<String, List<String>> byGroup = new java.util.TreeMap<>();
        rules.stream().filter(r -> r.exclusivityGroup() != null && !dominated.contains(r.id()))
                .forEach(r -> byGroup.computeIfAbsent(r.exclusivityGroup(), k -> new ArrayList<>()).add(r.id()));
        byGroup.values().removeIf(ids -> ids.size() < 2);   // a rule alone in its group has nothing to conflict with
        return new ArrayList<>(byGroup.values());
    }

    /** Optimistic saving if only rules outside {@code off} may be used: each unit gets its best share. */
    private long relaxedBound(Set<String> off) {
        long[] best = new long[pool.size()];
        for (Application a : component.candidates()) {
            if (off.contains(a.rule().id())) {
                continue;
            }
            long share = Math.ceilDiv(a.savingMinor(), a.unitCount());
            for (int entry : component.entries()) {
                if (a.consumed().get(entry) > 0) {
                    best[entry] = Math.max(best[entry], share);
                }
            }
        }
        long bound = 0;
        for (int entry : component.entries()) {
            bound += (long) pool.get(entry).count() * best[entry];
        }
        return bound;
    }

    private void searchWithInactive(Set<String> inactive) {
        multi = new ArrayList<>();
        perUnitBest = new Application[pool.size()];
        List<Application> active = new ArrayList<>();
        for (Application a : component.candidates()) {
            if (inactive.contains(a.rule().id())) {
                continue;
            }
            active.add(a);
        }
        for (Application a : active) {
            if (isPerUnit(a.rule())) {
                int entry = a.consumed().indexOf(1);
                if (perUnitBest[entry] == null || betterPerUnit(a, perUnitBest[entry])) {
                    perUnitBest[entry] = a;
                }
            } else {
                multi.add(a);
            }
        }
        multi.sort(GreedySolver.BIGGEST_SAVING_FIRST);
        boundRatio = boundRatios();
        remaining = pool.counts();
        chosen.clear();
        saving = 0;
        branch(0);
    }

    /** Decide how many times multi.get(i) is used, most first, then recurse to i + 1. */
    private void branch(int i) {
        if (nodes == nodeBudget) {
            outOfBudget = true;
            return;
        }
        nodes++;
        if (upperBound(i) < best.savingMinor()) {
            return;
        }
        if (i == multi.size()) {
            leaf();
            return;
        }
        Application a = multi.get(i);
        for (int k = maxUses(a); k >= 0 && !outOfBudget; k--) {
            use(a, k);
            branch(i + 1);
            use(a, -k);
        }
    }

    private void leaf() {
        long leafSaving = saving;
        for (int entry : component.entries()) {
            if (perUnitBest[entry] != null) {
                leafSaving += remaining[entry] * perUnitBest[entry].savingMinor();
            }
        }
        if (leafSaving < best.savingMinor()) {
            return;
        }
        List<Application> apps = new ArrayList<>(chosen);
        for (int entry : component.entries()) {
            for (int u = 0; perUnitBest[entry] != null && u < remaining[entry]; u++) {
                apps.add(perUnitBest[entry]);
            }
        }
        Solution candidate = new Solution(apps, leafSaving, false);
        if (SolutionOrder.compare(candidate, best) > 0) {
            best = candidate;
        }
    }

    /**
     * Optimistic bound: saving so far plus, for every unit left, the largest share per unit any
     * still-available application could give it. Valid because chosen applications never share
     * units, and an application's saving is the sum of its per-unit shares (rounded up here, D8).
     */
    private long upperBound(int i) {
        long bound = saving;
        for (int entry : component.entries()) {
            bound += remaining[entry] * boundRatio[i][entry];
        }
        return bound;
    }

    private long[][] boundRatios() {
        long[][] ratio = new long[multi.size() + 1][pool.size()];
        for (int entry = 0; entry < pool.size(); entry++) {
            ratio[multi.size()][entry] = perUnitBest[entry] == null ? 0 : perUnitBest[entry].savingMinor();
        }
        for (int i = multi.size() - 1; i >= 0; i--) {
            Application a = multi.get(i);
            long share = Math.ceilDiv(a.savingMinor(), a.unitCount());
            for (int entry = 0; entry < pool.size(); entry++) {
                ratio[i][entry] = a.consumed().get(entry) > 0
                        ? Math.max(ratio[i + 1][entry], share) : ratio[i + 1][entry];
            }
        }
        return ratio;
    }

    private int maxUses(Application a) {
        int max = Integer.MAX_VALUE;
        for (int entry = 0; entry < remaining.length; entry++) {
            int need = a.consumed().get(entry);
            if (need > 0) {
                max = Math.min(max, remaining[entry] / need);
            }
        }
        return max;
    }

    /** Apply {@code a} k times (negative k undoes). */
    private void use(Application a, int k) {
        for (int entry = 0; entry < remaining.length; entry++) {
            remaining[entry] -= k * a.consumed().get(entry);
        }
        saving += k * a.savingMinor();
        if (k > 0) {
            for (int n = 0; n < k; n++) {
                chosen.add(a);
            }
        } else {
            for (int n = 0; n < -k; n++) {
                chosen.remove(chosen.size() - 1);
            }
        }
    }

    /**
     * The leaf rule for one unit: bigger saving, then higher priority, then smaller rule id.
     * Exact for the whole tie-break (D27): saving and priority score add up per unit, and
     * giving every unit its smallest tied rule id maximises applications of the smallest ids.
     */
    private static boolean betterPerUnit(Application a, Application current) {
        if (a.savingMinor() != current.savingMinor()) {
            return a.savingMinor() > current.savingMinor();
        }
        if (a.rule().priority() != current.rule().priority()) {
            return a.rule().priority() > current.rule().priority();
        }
        return a.rule().id().compareTo(current.rule().id()) < 0;
    }

    private static boolean isPerUnit(Rule rule) {
        return rule.benefit() instanceof PercentOff || rule.benefit() instanceof FixedOff;
    }
}
