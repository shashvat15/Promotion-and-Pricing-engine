package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.UnitPool;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.aptos.promo.pricing.TestRules.buyXGetY;
import static com.aptos.promo.pricing.TestRules.categories;
import static com.aptos.promo.pricing.TestRules.fixed;
import static com.aptos.promo.pricing.TestRules.inGroup;
import static com.aptos.promo.pricing.TestRules.line;
import static com.aptos.promo.pricing.TestRules.percent;
import static com.aptos.promo.pricing.TestRules.pool;
import static com.aptos.promo.pricing.TestRules.skus;
import static org.assertj.core.api.Assertions.assertThat;

class GreedySolverTest {

    private static List<Application> candidates(UnitPool pool, Rule... rules) {
        return List.of(rules).stream()
                .flatMap(r -> CandidateGenerator.generate(r, pool).applications().stream())
                .toList();
    }

    @Test
    void greedyTakesTheBiggestSingleSavingAndMissesTheOptimumOnTheWorkedExample() {
        // 2 shirts at 2000 + 1 cap at 1000. X: buy 2 shirts get a cap free (1000). Y: 40% off shirts (800 each).
        UnitPool pool = pool(line("shirt", "shirts", 2000, 2), line("cap", "hats", 1000, 1));
        Rule x = buyXGetY("X", skus("shirt"), 2, skus("cap"), 1);
        Rule y = percent("Y", 4000, categories("shirts"));

        Solution s = GreedySolver.solve(pool, candidates(pool, x, y));

        // Greedy: X (1000) uses both shirts, so Y gets nothing. Total 5000 - 1000 = 4000, not the optimal 3400.
        assertThat(s.savingMinor()).isEqualTo(1000);
        assertThat(pool.grossMinor() - s.savingMinor()).isEqualTo(4000);
        assertThat(s.applications()).extracting(a -> a.rule().id()).containsExactly("X");
        assertThat(s.truncated()).isFalse();
    }

    @Test
    void perUnitRulesRepeatUntilUnitsRunOut() {
        UnitPool pool = pool(line("shirt", "shirts", 2000, 3));

        Solution s = GreedySolver.solve(pool, candidates(pool, percent("Y", 4000, categories("shirts"))));

        assertThat(s.applications()).hasSize(3);
        assertThat(s.savingMinor()).isEqualTo(2400);
    }

    @Test
    void onlyOneRuleOfAnExclusivityGroupIsUsedAcrossTheWholeCart() {
        UnitPool pool = pool(line("shirt", "shirts", 2000, 1), line("tee", "tees", 1000, 1));
        Rule p = inGroup(percent("P", 1000, categories("shirts", "tees")), "G");
        Rule q = inGroup(fixed("Q", 300, skus("shirt")), "G");

        Solution s = GreedySolver.solve(pool, candidates(pool, p, q));

        // Q on the shirt saves 300 (best single). P would save 100 on the tee but is in Q's group.
        assertThat(s.applications()).extracting(a -> a.rule().id()).containsExactly("Q");
        assertThat(s.savingMinor()).isEqualTo(300);
    }

    @Test
    void equalSavingsAreBrokenByRuleIdSoTheAnswerIsStable() {
        UnitPool pool = pool(line("shirt", "shirts", 2000, 1));

        Solution s = GreedySolver.solve(pool, candidates(pool,
                fixed("B", 500, skus("shirt")), fixed("A", 500, skus("shirt"))));

        assertThat(s.applications()).extracting(a -> a.rule().id()).containsExactly("A");
    }
}
