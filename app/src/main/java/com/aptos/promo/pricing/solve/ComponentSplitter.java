package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.UnitPool;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Splits the cart into independent components with union-find over pool entries.
 * A rule joins every entry any of its applications can use; rules in the same exclusivity
 * group are joined too, because choosing one of them affects the others. Two entries in
 * different components can never appear in the same decision, so each is solved alone.
 */
final class ComponentSplitter {

    private ComponentSplitter() {
    }

    /** @param candidatesByRule rule id -> candidates; rules with no candidates are left out */
    static List<Component> split(UnitPool pool, SortedMap<String, List<Application>> candidatesByRule) {
        int[] parent = new int[pool.size()];
        for (int i = 0; i < parent.length; i++) {
            parent[i] = i;
        }

        Map<String, Integer> firstEntryOfGroup = new TreeMap<>();
        Map<String, Integer> firstEntryOfRule = new TreeMap<>();
        for (Map.Entry<String, List<Application>> e : candidatesByRule.entrySet()) {
            int first = -1;
            for (Application a : e.getValue()) {
                for (int i = 0; i < pool.size(); i++) {
                    if (a.consumed().get(i) > 0) {
                        if (first < 0) {
                            first = i;
                        }
                        union(parent, first, i);
                    }
                }
            }
            if (first < 0) {
                continue;   // no way to apply this rule: not part of any component
            }
            firstEntryOfRule.put(e.getKey(), first);
            String group = e.getValue().get(0).rule().exclusivityGroup();
            if (group != null) {
                Integer groupEntry = firstEntryOfGroup.putIfAbsent(group, first);
                if (groupEntry != null) {
                    union(parent, groupEntry, first);
                }
            }
        }

        // Bucket entries and rules by root; a TreeMap keyed by the smallest entry keeps components in cart order.
        SortedMap<Integer, List<Integer>> entriesByRoot = new TreeMap<>();
        for (int i = 0; i < pool.size(); i++) {
            entriesByRoot.computeIfAbsent(find(parent, i), r -> new ArrayList<>()).add(i);
        }
        SortedMap<Integer, Component> byFirstEntry = new TreeMap<>();
        entriesByRoot.forEach((root, entries) -> {
            List<Rule> rules = new ArrayList<>();
            List<Application> apps = new ArrayList<>();
            firstEntryOfRule.forEach((ruleId, entry) -> {
                if (find(parent, entry) == root) {
                    List<Application> ruleApps = candidatesByRule.get(ruleId);
                    rules.add(ruleApps.get(0).rule());
                    apps.addAll(ruleApps);
                }
            });
            if (!rules.isEmpty()) {
                byFirstEntry.put(entries.get(0), new Component(entries, rules, apps));
            }
        });
        return new ArrayList<>(byFirstEntry.values());
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];   // path halving keeps the trees shallow
            i = parent[i];
        }
        return i;
    }

    private static void union(int[] parent, int a, int b) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        // Smaller index becomes the root, so the result never depends on visiting order.
        if (ra < rb) {
            parent[rb] = ra;
        } else if (rb < ra) {
            parent[ra] = rb;
        }
    }
}
