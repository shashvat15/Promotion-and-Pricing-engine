package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.CartLine;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.Scope;
import com.aptos.promo.pricing.model.UnitPool;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

import java.util.ArrayList;
import java.util.List;

import static com.aptos.promo.pricing.TestRules.buyXGetY;
import static com.aptos.promo.pricing.TestRules.bundle;
import static com.aptos.promo.pricing.TestRules.categories;
import static com.aptos.promo.pricing.TestRules.fixed;
import static com.aptos.promo.pricing.TestRules.inGroup;
import static com.aptos.promo.pricing.TestRules.line;
import static com.aptos.promo.pricing.TestRules.percent;
import static com.aptos.promo.pricing.TestRules.pool;
import static com.aptos.promo.pricing.TestRules.skus;
import static com.aptos.promo.pricing.TestRules.slot;
import static com.aptos.promo.pricing.TestRules.withPriority;
import static org.assertj.core.api.Assertions.assertThat;

/** Random carts of up to 8 units against the brute-force oracle and the greedy baseline. */
class BranchAndBoundPropertiesTest {

    record Case(UnitPool pool, List<Rule> rules) {
        List<Application> candidates() {
            return rules.stream().flatMap(r -> CandidateGenerator.generate(r, pool).applications().stream()).toList();
        }

        SearchResult search() {
            return ItemSearch.solve(pool, rules, BranchAndBoundSolver.DEFAULT_NODE_BUDGET);
        }
    }

    @Property(tries = 3000)
    void branchAndBoundPicksExactlyTheSameWinnerAsBruteForce(@ForAll("cases") Case c) {
        SearchResult r = c.search();
        Solution oracle = BruteForceSolver.solve(c.pool(), c.candidates());

        assertThat(r.solution().truncated()).isFalse();
        // Not just the same total: same priority score, same applications per rule, same units per rule.
        assertThat(SolutionOrder.key(r.solution())).isEqualTo(SolutionOrder.key(oracle));
    }

    @Property(tries = 2000)
    void branchAndBoundIsNeverWorseThanGreedy(@ForAll("cases") Case c) {
        Solution greedy = GreedySolver.solve(c.pool(), c.candidates());

        assertThat(c.search().solution().savingMinor()).isGreaterThanOrEqualTo(greedy.savingMinor());
    }

    @Property(tries = 500)
    void searchingTheSameCartTwiceGivesTheSameSolution(@ForAll("cases") Case c) {
        assertThat(c.search()).isEqualTo(c.search());
    }

    @Property(tries = 1000)
    void theChosenApplicationsNeverUseMoreUnitsThanTheCartHasOrBreakExclusivity(@ForAll("cases") Case c) {
        Solution s = c.search().solution();

        int[] used = new int[c.pool().size()];
        s.applications().forEach(a -> {
            for (int i = 0; i < used.length; i++) {
                used[i] += a.consumed().get(i);
            }
        });
        for (int i = 0; i < used.length; i++) {
            assertThat(used[i]).isLessThanOrEqualTo(c.pool().get(i).count());
        }
        s.applications().stream()
                .filter(a -> a.rule().exclusivityGroup() != null)
                .collect(java.util.stream.Collectors.groupingBy(a -> a.rule().exclusivityGroup(),
                        java.util.stream.Collectors.mapping(a -> a.rule().id(), java.util.stream.Collectors.toSet())))
                .forEach((group, ruleIds) -> assertThat(ruleIds).as("rules used in group " + group).hasSize(1));
        assertThat(s.savingMinor()).isEqualTo(s.applications().stream().mapToLong(Application::savingMinor).sum());
    }

    // ---- generators: 1-4 SKUs in 2 categories, at most 8 units; 1-5 rules of every item type

    @Provide
    Arbitrary<Case> cases() {
        Arbitrary<List<CartLine>> lines = Arbitraries.integers().between(1, 4).flatMap(n ->
                Combinators.combine(
                        Arbitraries.longs().between(2, 100).map(p -> p * 50).list().ofSize(n),
                        Arbitraries.integers().between(1, 3).list().ofSize(n),
                        Arbitraries.integers().between(0, 1).list().ofSize(n)
                ).as((prices, qtys, cats) -> {
                    List<CartLine> ls = new ArrayList<>();
                    for (int i = 0; i < n; i++) {
                        ls.add(line("s" + i, "c" + cats.get(i), prices.get(i), qtys.get(i)));
                    }
                    return ls;
                })).filter(ls -> ls.stream().mapToInt(CartLine::quantity).sum() <= 8);

        return Combinators.combine(lines, rule().list().ofMinSize(1).ofMaxSize(5).uniqueElements(Rule::id))
                .as((ls, rules) -> new Case(pool(ls.toArray(CartLine[]::new)), rules));
    }

    private Arbitrary<Rule> rule() {
        Arbitrary<Scope> scope = Arbitraries.oneOf(
                Arbitraries.integers().between(0, 3).map(i -> skus("s" + i)),
                Arbitraries.integers().between(0, 1).map(i -> categories("c" + i)));
        Arbitrary<Rule> bare = Arbitraries.oneOf(
                Combinators.combine(Arbitraries.integers().between(500, 6000), scope)
                        .as((bp, s) -> percent("tmp", bp, s)),
                Combinators.combine(Arbitraries.longs().between(1, 40).map(a -> a * 50), scope)
                        .as((amt, s) -> fixed("tmp", amt, s)),
                Combinators.combine(scope, Arbitraries.integers().between(1, 2), scope, Arbitraries.integers().between(1, 2))
                        .as((b, bc, g, gc) -> buyXGetY("tmp", b, bc, g, gc)),
                Combinators.combine(scope, scope, Arbitraries.longs().between(1, 100).map(p -> p * 50))
                        .as((s1, s2, price) -> bundle("tmp", price, slot(s1, 1), slot(s2, 1))));

        return Combinators.combine(bare, Arbitraries.strings().withCharRange('A', 'Z').ofLength(3),
                        Arbitraries.of("", "G1", "G2"), Arbitraries.integers().between(0, 3))
                .as((r, id, group, priority) -> {
                    Rule named = new Rule(id, null, priority, null, r.level(), r.scope(), r.conditions(), r.benefit(), null);
                    return group.isEmpty() ? withPriority(named, priority) : inGroup(named, group);
                });
    }
}
