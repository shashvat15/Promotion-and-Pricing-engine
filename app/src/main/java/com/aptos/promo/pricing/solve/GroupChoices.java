package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Rule;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The root choices of the search: for each exclusivity group with 2+ rules in a component,
 * use one of its rules (in id order) or none (D10). Each element is the set of rule ids
 * switched off by one combination. Generated lazily like an odometer, so a component with
 * many groups does not build every combination up front; the node budget stops it instead.
 */
final class GroupChoices implements Iterable<Set<String>> {

    private final List<List<String>> options;

    private GroupChoices(List<List<String>> options) {
        this.options = options;
    }

    static GroupChoices of(List<Rule> rules) {
        SortedMap<String, List<String>> groups = new TreeMap<>();
        rules.stream().filter(r -> r.exclusivityGroup() != null).sorted(java.util.Comparator.comparing(Rule::id))
                .forEach(r -> groups.computeIfAbsent(r.exclusivityGroup(), g -> new ArrayList<>()).add(r.id()));
        groups.values().removeIf(ids -> ids.size() < 2);   // a rule alone in its group has nothing to conflict with
        return new GroupChoices(new ArrayList<>(groups.values()));
    }

    @Override
    public Iterator<Set<String>> iterator() {
        return new Iterator<>() {
            // digits[g] picks options.get(g).get(digits[g]); digits[g] == size means "none of this group".
            private final int[] digits = new int[options.size()];
            private boolean done = false;

            @Override
            public boolean hasNext() {
                return !done;
            }

            @Override
            public Set<String> next() {
                if (done) {
                    throw new NoSuchElementException();
                }
                Set<String> inactive = new TreeSet<>();
                for (int g = 0; g < options.size(); g++) {
                    List<String> ids = options.get(g);
                    for (int r = 0; r < ids.size(); r++) {
                        if (r != digits[g]) {
                            inactive.add(ids.get(r));
                        }
                    }
                }
                advance();
                return inactive;
            }

            private void advance() {
                for (int g = options.size() - 1; g >= 0; g--) {
                    if (++digits[g] <= options.get(g).size()) {
                        return;
                    }
                    digits[g] = 0;
                }
                done = true;
            }
        };
    }
}
