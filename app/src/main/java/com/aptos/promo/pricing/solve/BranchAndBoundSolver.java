package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.FixedOff;
import com.aptos.promo.pricing.model.PercentOff;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.UnitPool;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Exact best-price search for one component.
 *
 * <ol>
 *   <li>Start from the greedy answer, so the result is never worse than greedy.</li>
 *   <li>For every exclusivity group with 2+ rules here, try each rule, then none (D10).</li>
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

    public static final long DEFAULT_NODE_BUDGET = 50_000;

    public record Search(Solution solution, long nodes) {
    }

    private final UnitPool pool;
    private final Component component;
    private final long nodeBudget;
    private long nodes;
    private boolean outOfBudget;
    private Solution best;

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
        for (Set<String> inactive : GroupChoices.of(component.rules())) {
            s.searchWithInactive(inactive);
            if (s.outOfBudget) {
                break;
            }
        }
        Solution result = new Solution(s.best.applications(), s.best.savingMinor(), s.outOfBudget);
        return new Search(result, s.nodes);
    }

    private void searchWithInactive(Set<String> inactive) {
        multi = new ArrayList<>();
        perUnitBest = new Application[pool.size()];
        for (Application a : component.candidates()) {
            if (inactive.contains(a.rule().id())) {
                continue;
            }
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
