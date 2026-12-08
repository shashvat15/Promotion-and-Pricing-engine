package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;

import java.util.Arrays;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Which of two item-level solutions is better (D2, D27), in order:
 * <ol>
 *   <li>bigger saving (= lower total);</li>
 *   <li>higher priority score: the sum, over every discounted unit, of the priority of the rule
 *       covering it (a priority-50 bundle over 2 units scores 100);</li>
 *   <li>at the smallest rule id applied a different number of times, the one applying it more;</li>
 *   <li>at the smallest (rule id, pool entry) where units used differ, the one using more.</li>
 * </ol>
 * Steps 1 and 2 add up per unit and across components; steps 3 and 4 are decided at a key that
 * belongs to one component. So solving components separately gives the same winner as solving
 * the whole cart, and the per-unit leaf rule in {@link BranchAndBoundSolver} is exact.
 */
final class SolutionOrder {

    private SolutionOrder() {
    }

    /** What the tie-break looks at after saving; two solutions with equal keys are equally good. */
    record Key(long savingMinor, long priorityScore, SortedMap<String, Integer> countsByRule,
               SortedMap<String, List<Integer>> unitsByRule) {
    }

    static Key key(Solution s) {
        SortedMap<String, List<Integer>> units = new TreeMap<>();
        unitsByRule(s).forEach((id, u) -> units.put(id, Arrays.stream(u).boxed().toList()));
        return new Key(s.savingMinor(), priorityScore(s), countsByRule(s), units);
    }

    /** Positive if {@code a} is better than {@code b}, negative if worse, 0 if equal on every step. */
    static int compare(Solution a, Solution b) {
        int c = Long.compare(a.savingMinor(), b.savingMinor());
        if (c != 0) {
            return c;
        }
        c = Long.compare(priorityScore(a), priorityScore(b));
        if (c != 0) {
            return c;
        }
        c = compareCounts(countsByRule(a), countsByRule(b));
        if (c != 0) {
            return c;
        }
        return compareUnits(unitsByRule(a), unitsByRule(b));
    }

    /**
     * Weighted per discounted unit, not per application or per rule: otherwise several
     * low-priority applications could outvote one high-priority bundle over the same units.
     */
    private static long priorityScore(Solution s) {
        long score = 0;
        for (Application a : s.applications()) {
            score += (long) a.rule().priority() * a.unitCount();
        }
        return score;
    }

    private static SortedMap<String, Integer> countsByRule(Solution s) {
        SortedMap<String, Integer> counts = new TreeMap<>();
        s.applications().forEach(a -> counts.merge(a.rule().id(), 1, Integer::sum));
        return counts;
    }

    private static SortedMap<String, int[]> unitsByRule(Solution s) {
        SortedMap<String, int[]> units = new TreeMap<>();
        for (Application a : s.applications()) {
            int[] u = units.computeIfAbsent(a.rule().id(), k -> new int[a.consumed().size()]);
            for (int i = 0; i < u.length; i++) {
                u[i] += a.consumed().get(i);
            }
        }
        return units;
    }

    private static int compareCounts(SortedMap<String, Integer> a, SortedMap<String, Integer> b) {
        for (String id : union(a, b)) {
            int c = Integer.compare(a.getOrDefault(id, 0), b.getOrDefault(id, 0));
            if (c != 0) {
                return c;
            }
        }
        return 0;
    }

    private static int compareUnits(SortedMap<String, int[]> a, SortedMap<String, int[]> b) {
        for (String id : union(a, b)) {
            int[] ua = a.get(id);
            int[] ub = b.get(id);
            int length = ua != null ? ua.length : ub.length;
            for (int i = 0; i < length; i++) {
                int c = Integer.compare(ua == null ? 0 : ua[i], ub == null ? 0 : ub[i]);
                if (c != 0) {
                    return c;
                }
            }
        }
        return 0;
    }

    private static TreeSet<String> union(SortedMap<String, ?> a, SortedMap<String, ?> b) {
        TreeSet<String> keys = new TreeSet<>(a.keySet());
        keys.addAll(b.keySet());
        return keys;
    }
}
