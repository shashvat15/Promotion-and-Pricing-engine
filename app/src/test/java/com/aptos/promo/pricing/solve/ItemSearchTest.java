package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.CartLine;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.UnitPool;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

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

class ItemSearchTest {

    private static List<Application> allCandidates(UnitPool pool, List<Rule> rules) {
        return rules.stream().flatMap(r -> CandidateGenerator.generate(r, pool).applications().stream()).toList();
    }

    @Test
    void workedExampleFindsThe3400OptimumThatGreedyMisses() {
        UnitPool pool = pool(line("shirt", "shirts", 2000, 2), line("cap", "hats", 1000, 1));
        List<Rule> rules = List.of(
                buyXGetY("X", skus("shirt"), 2, skus("cap"), 1),
                percent("Y", 4000, categories("shirts")));

        SearchResult r = ItemSearch.solve(pool, rules, BranchAndBoundSolver.DEFAULT_NODE_BUDGET);

        assertThat(pool.grossMinor() - r.solution().savingMinor()).isEqualTo(3400);
        assertThat(r.solution().applications()).extracting(a -> a.rule().id()).containsOnly("Y").hasSize(2);
        assertThat(r.solution().truncated()).isFalse();
        // Greedy on the same input: 4000.
        assertThat(pool.grossMinor() - GreedySolver.solve(pool, allCandidates(pool, rules)).savingMinor())
                .isEqualTo(4000);
    }

    @Test
    void cheaperShirtsFillTheOfferSoTheDearOnesGetThePercentage() {
        // The D1 case: X must use the 2000 shirts so Y can take 40% of the 3000 ones.
        UnitPool pool = pool(line("cap", "hats", 1000, 1),
                line("shirt-a", "shirts", 3000, 2), line("shirt-b", "shirts", 2000, 2));
        List<Rule> rules = List.of(
                buyXGetY("X", categories("shirts"), 2, skus("cap"), 1),
                percent("Y", 4000, skus("shirt-a")));

        SearchResult r = ItemSearch.solve(pool, rules, BranchAndBoundSolver.DEFAULT_NODE_BUDGET);

        // X saves 1000 (cap) using both B shirts; Y saves 1200 on each A shirt. 1000 + 2400 = 3400.
        assertThat(r.solution().savingMinor()).isEqualTo(3400);
        assertThat(r.solution().truncated()).isFalse();
    }

    @Test
    void exclusivityGroupPicksTheRuleGivingTheLowerTotal() {
        UnitPool pool = pool(line("shirt", "shirts", 2000, 2));
        Rule p = inGroup(percent("P", 1000, categories("shirts")), "G");
        Rule q = inGroup(percent("Q", 1500, categories("shirts")), "G");

        SearchResult r = ItemSearch.solve(pool, List.of(p, q), BranchAndBoundSolver.DEFAULT_NODE_BUDGET);

        assertThat(r.solution().applications()).extracting(a -> a.rule().id()).containsOnly("Q");
        assertThat(r.solution().savingMinor()).isEqualTo(600);
        assertThat(r.solution().truncated()).isFalse();
    }

    @Test
    void equalSavingIsDecidedByPriorityPerDiscountedUnit() {
        // Both options save 400 on two shirts. Bundle: priority 50 x 2 units = 100.
        // Per-unit rule: priority 30 x 2 units = 60. Counting per application (50 vs 30 + 30) would pick wrongly.
        UnitPool pool = pool(line("shirt", "shirts", 1000, 2));
        Rule pair = withPriority(bundle("PAIR", 1600, slot(skus("shirt"), 2)), 50);
        Rule each = withPriority(fixed("EACH", 200, skus("shirt")), 30);

        SearchResult r = ItemSearch.solve(pool, List.of(each, pair), BranchAndBoundSolver.DEFAULT_NODE_BUDGET);

        assertThat(r.solution().applications()).extracting(a -> a.rule().id()).containsExactly("PAIR");
    }

    @Test
    void tiedPerUnitRulesGoToTheHigherPriorityThenTheSmallerId() {
        UnitPool pool = pool(line("shirt", "shirts", 1000, 3));
        Rule b = fixed("B", 100, skus("shirt"));
        Rule a = fixed("A", 100, skus("shirt"));
        Rule c = withPriority(fixed("C", 100, skus("shirt")), 1);

        assertThat(ItemSearch.solve(pool, List.of(a, b), BranchAndBoundSolver.DEFAULT_NODE_BUDGET)
                .solution().applications()).extracting(x -> x.rule().id()).containsOnly("A").hasSize(3);
        assertThat(ItemSearch.solve(pool, List.of(a, b, c), BranchAndBoundSolver.DEFAULT_NODE_BUDGET)
                .solution().applications()).extracting(x -> x.rule().id()).containsOnly("C").hasSize(3);
    }

    @Test
    void independentPartsOfTheCartAreSolvedSeparatelyAndAddUp() {
        UnitPool pool = pool(line("cap", "hats", 1000, 1), line("shirt", "shirts", 2000, 2),
                line("sock", "socks", 300, 4));
        List<Rule> rules = List.of(
                buyXGetY("X", skus("shirt"), 2, skus("cap"), 1),
                percent("Y", 4000, categories("shirts")),
                bundle("SOCKS", 1000, slot(skus("sock"), 4)));

        SearchResult r = ItemSearch.solve(pool, rules, BranchAndBoundSolver.DEFAULT_NODE_BUDGET);

        assertThat(r.components()).isEqualTo(2);
        assertThat(r.solution().savingMinor()).isEqualTo(1600 + 200);
    }

    @Test
    void aPathologicalCartHitsTheNodeBudgetAndIsStillNoWorseThanGreedy() {
        // Ten SKUs in one category, five of each, and three overlapping multi-unit offers:
        // hundreds of candidate mixes in one component, far beyond what the budget can explore.
        List<CartLine> lines = new ArrayList<>();
        IntStream.range(0, 10).forEach(i -> lines.add(line("f%02d".formatted(i), "food", 1000 + 37L * i, 5)));
        UnitPool pool = pool(lines.toArray(CartLine[]::new));
        List<Rule> rules = List.of(
                bundle("PAIR", 1500, slot(categories("food"), 2)),
                buyXGetY("B2G1", categories("food"), 2, categories("food"), 1),
                bundle("FEAST", 3000, slot(categories("food"), 4)),
                percent("TEN", 1000, categories("food")),
                fixed("FLAT", 150, categories("food")));

        SearchResult r = ItemSearch.solve(pool, rules, BranchAndBoundSolver.DEFAULT_NODE_BUDGET);
        Solution greedy = GreedySolver.solve(pool, allCandidates(pool, rules));

        assertThat(r.solution().truncated()).isTrue();
        assertThat(r.nodes()).isEqualTo(BranchAndBoundSolver.DEFAULT_NODE_BUDGET);
        assertThat(r.solution().savingMinor()).isGreaterThanOrEqualTo(greedy.savingMinor());
    }

    @Test
    void aZeroBudgetFallsBackToGreedyAndSaysSo() {
        UnitPool pool = pool(line("shirt", "shirts", 2000, 2), line("cap", "hats", 1000, 1));
        List<Rule> rules = List.of(
                buyXGetY("X", skus("shirt"), 2, skus("cap"), 1),
                percent("Y", 4000, categories("shirts")));

        SearchResult r = ItemSearch.solve(pool, rules, 0);

        assertThat(r.solution().truncated()).isTrue();
        assertThat(r.nodeBudgetHit()).isTrue();
        assertThat(r.candidateCapHit()).isFalse();
        assertThat(r.solution().savingMinor()).isEqualTo(1000);  // greedy's answer, nothing worse
    }

    @Test
    void hittingTheCandidateCapIsReportedSeparatelyFromTheNodeBudget() {
        // 30 SKUs in one category and a 3-unit bundle: more mixes than the candidate cap (D21).
        List<CartLine> lines = new ArrayList<>();
        IntStream.range(0, 30).forEach(i -> lines.add(line("sku-%02d".formatted(i), "food", 1000 + i, 3)));
        UnitPool pool = pool(lines.toArray(CartLine[]::new));

        SearchResult r = ItemSearch.solve(pool, List.of(bundle("MEAL", 1, slot(categories("food"), 3))),
                BranchAndBoundSolver.DEFAULT_NODE_BUDGET);

        assertThat(r.candidateCapHit()).isTrue();
        assertThat(r.solution().truncated()).isTrue();
    }
}
