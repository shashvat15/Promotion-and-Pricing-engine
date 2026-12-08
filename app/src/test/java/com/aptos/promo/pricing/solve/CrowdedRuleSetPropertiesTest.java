package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.CartLine;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.Scope;
import com.aptos.promo.pricing.model.UnitPool;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Assume;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.LongRange;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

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

/**
 * Crowded rule sets, where the search may stop at its node budget before proving the best answer
 * (known limit, D56-D58). The answer may then not be the cheapest, but these promises must still hold:
 * <ul>
 *   <li>it is never silently worse: if it differs from the full search, it is flagged truncated;</li>
 *   <li>it is never worse than greedy;</li>
 *   <li>it is still valid (no unit used twice, one rule per exclusivity group) and deterministic;</li>
 *   <li>a bigger budget never gives a worse answer.</li>
 * </ul>
 * Carts of up to 16 units against 8-16 overlapping rules, 60% of them in 4 exclusivity groups,
 * searched with budgets of 0-3,000 nodes so that truncation is common.
 */
class CrowdedRuleSetPropertiesTest {

    record Case(UnitPool pool, List<Rule> rules) {
        List<Application> candidates() {
            return rules.stream().flatMap(r -> CandidateGenerator.generate(r, pool).applications().stream()).toList();
        }

        Solution search(long budget) {
            return ItemSearch.solve(pool, rules, budget).solution();
        }

        /** The full search with the production budget; cases it cannot finish are skipped. */
        Solution reference() {
            Solution full = search(BranchAndBoundSolver.DEFAULT_NODE_BUDGET);
            Assume.that(!full.truncated());
            return full;
        }
    }

    @Property(tries = 400)
    void anAnswerThatIsNotTheBestIsAlwaysFlaggedTruncated(@ForAll("crowded") Case c,
                                                          @ForAll @LongRange(min = 0, max = 3_000) long budget) {
        Solution best = c.reference();
        Solution cut = c.search(budget);
        net.jqwik.api.statistics.Statistics.label("outcome").collect(!cut.truncated() ? "finished"
                : cut.savingMinor() < best.savingMinor() ? "truncated, not the best" : "truncated, still the best");

        if (!cut.truncated()) {
            assertThat(SolutionOrder.key(cut)).as("an untruncated answer must be the proven best").isEqualTo(SolutionOrder.key(best));
        }
        assertThat(cut.savingMinor()).isLessThanOrEqualTo(best.savingMinor());
    }

    @Property(tries = 400)
    void aTruncatedAnswerIsNeverWorseThanGreedy(@ForAll("crowded") Case c,
                                                @ForAll @LongRange(min = 0, max = 3_000) long budget) {
        Solution greedy = GreedySolver.solve(c.pool(), c.candidates());

        assertThat(c.search(budget).savingMinor()).isGreaterThanOrEqualTo(greedy.savingMinor());
    }

    @Property(tries = 300)
    void aTruncatedAnswerIsStillValid(@ForAll("crowded") Case c, @ForAll @LongRange(min = 0, max = 3_000) long budget) {
        Solution s = c.search(budget);

        int[] used = new int[c.pool().size()];
        s.applications().forEach(a -> {
            for (int i = 0; i < used.length; i++) {
                used[i] += a.consumed().get(i);
            }
        });
        for (int i = 0; i < used.length; i++) {
            assertThat(used[i]).isLessThanOrEqualTo(c.pool().get(i).count());
        }
        Map<String, Set<String>> rulesPerGroup = s.applications().stream()
                .filter(a -> a.rule().exclusivityGroup() != null)
                .collect(Collectors.groupingBy(a -> a.rule().exclusivityGroup(),
                        Collectors.mapping(a -> a.rule().id(), Collectors.toSet())));
        rulesPerGroup.forEach((group, ids) -> assertThat(ids).as("rules used in group " + group).hasSize(1));
        assertThat(s.savingMinor()).isEqualTo(s.applications().stream().mapToLong(Application::savingMinor).sum());
    }

    @Property(tries = 200)
    void aTruncatedSearchGivesTheSameAnswerEveryTime(@ForAll("crowded") Case c,
                                                     @ForAll @LongRange(min = 0, max = 3_000) long budget) {
        assertThat(ItemSearch.solve(c.pool(), c.rules(), budget)).isEqualTo(ItemSearch.solve(c.pool(), c.rules(), budget));
    }

    @Property(tries = 300)
    void aBiggerBudgetNeverGivesAWorseAnswer(@ForAll("crowded") Case c,
                                             @ForAll @LongRange(min = 0, max = 2_000) long budget) {
        assertThat(c.search(budget * 4 + 1).savingMinor()).isGreaterThanOrEqualTo(c.search(budget).savingMinor());
    }

    @Property(tries = 50)
    void truncationActuallyHappensInTheseCases(@ForAll("crowded") Case c) {
        // Guard against a generator too easy to exercise anything: with no budget at all, any cart
        // with more than one candidate must be cut short.
        Assume.that(c.candidates().size() > 1);
        assertThat(c.search(0).truncated()).isTrue();
    }

    // ---- generators: 3-6 SKUs in 3 categories, at most 16 units; 8-16 rules, 60% in groups G1-G4

    @Provide
    Arbitrary<Case> crowded() {
        Arbitrary<List<CartLine>> lines = Arbitraries.integers().between(3, 6).flatMap(n ->
                Combinators.combine(
                        Arbitraries.longs().between(2, 100).map(p -> p * 50).list().ofSize(n),
                        Arbitraries.integers().between(1, 4).list().ofSize(n),
                        Arbitraries.integers().between(0, 2).list().ofSize(n)
                ).as((prices, qtys, cats) -> {
                    List<CartLine> ls = new ArrayList<>();
                    for (int i = 0; i < n; i++) {
                        ls.add(line("s" + i, "c" + cats.get(i), prices.get(i), qtys.get(i)));
                    }
                    return ls;
                })).filter(ls -> ls.stream().mapToInt(CartLine::quantity).sum() <= 16);

        return Combinators.combine(lines, rule().list().ofMinSize(8).ofMaxSize(16).uniqueElements(Rule::id))
                .as((ls, rules) -> new Case(pool(ls.toArray(CartLine[]::new)), rules));
    }

    private Arbitrary<Rule> rule() {
        Arbitrary<Scope> scope = Arbitraries.oneOf(
                Arbitraries.integers().between(0, 5).map(i -> skus("s" + i)),
                Arbitraries.integers().between(0, 2).map(i -> categories("c" + i)));
        Arbitrary<Rule> bare = Arbitraries.oneOf(
                Combinators.combine(Arbitraries.integers().between(500, 6000), scope)
                        .as((bp, s) -> percent("tmp", bp, s)),
                Combinators.combine(Arbitraries.longs().between(1, 40).map(a -> a * 50), scope)
                        .as((amt, s) -> fixed("tmp", amt, s)),
                Combinators.combine(scope, Arbitraries.integers().between(1, 3), scope, Arbitraries.integers().between(1, 2))
                        .as((b, bc, g, gc) -> buyXGetY("tmp", b, bc, g, gc)),
                Combinators.combine(scope, scope, Arbitraries.longs().between(1, 100).map(p -> p * 50))
                        .as((s1, s2, price) -> bundle("tmp", price, slot(s1, 1), slot(s2, 1))));

        return Combinators.combine(bare, Arbitraries.strings().withCharRange('A', 'Z').ofLength(4),
                        Arbitraries.frequencyOf(
                                net.jqwik.api.Tuple.of(4, Arbitraries.just("")),
                                net.jqwik.api.Tuple.of(6, Arbitraries.of("G1", "G2", "G3", "G4"))),
                        Arbitraries.integers().between(0, 3))
                .as((r, id, group, priority) -> {
                    Rule named = new Rule(id, null, priority, null, r.level(), r.scope(), r.conditions(), r.benefit(), null);
                    return group.isEmpty() ? withPriority(named, priority) : inGroup(named, group);
                });
    }
}
