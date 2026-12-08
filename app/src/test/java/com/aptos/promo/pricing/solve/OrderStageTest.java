package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Rule;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.LongRange;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.aptos.promo.pricing.TestRules.inGroup;
import static com.aptos.promo.pricing.TestRules.orderAmount;
import static com.aptos.promo.pricing.TestRules.orderPercent;
import static com.aptos.promo.pricing.TestRules.withPriority;
import static org.assertj.core.api.Assertions.assertThat;

class OrderStageTest {

    @Test
    void thresholdIsTestedOnGrossAndTheDiscountIsTakenFromNet() {
        Rule tenPercentOver5000 = orderPercent("O", 5000, 1000);

        // Gross 6000 meets the threshold even though item discounts brought net down to 4000.
        OrderDiscount met = OrderStage.apply(List.of(tenPercentOver5000), 6000, 4000);
        OrderDiscount notMet = OrderStage.apply(List.of(tenPercentOver5000), 4999, 4999);

        assertThat(met.totalMinor()).isEqualTo(400);
        assertThat(met.byRule()).containsExactly(org.assertj.core.api.Assertions.entry("O", 400L));
        assertThat(notMet.totalMinor()).isZero();
        assertThat(notMet.byRule()).isEmpty();
    }

    @Test
    void onlyTheBestRuleOfAGroupAppliesAndDifferentGroupsStack() {
        Rule small = inGroup(orderAmount("G-SMALL", 0, 100), "G");
        Rule big = inGroup(orderAmount("G-BIG", 0, 300), "G");
        Rule ungroupedA = orderAmount("U-A", 0, 50);
        Rule ungroupedB = orderAmount("U-B", 0, 20);

        OrderDiscount d = OrderStage.apply(List.of(small, big, ungroupedA, ungroupedB), 10_000, 10_000);

        // A null group is a group of its own, so both ungrouped rules stack with the best of G.
        assertThat(d.byRule()).containsOnlyKeys("G-BIG", "U-A", "U-B");
        assertThat(d.totalMinor()).isEqualTo(370);
    }

    @Test
    void groupTieGoesToHigherPriorityThenSmallerId() {
        Rule a = inGroup(orderAmount("A", 0, 100), "G");
        Rule b = withPriority(inGroup(orderAmount("B", 0, 100), "G"), 5);
        Rule c = inGroup(orderAmount("C", 0, 100), "G");

        assertThat(OrderStage.apply(List.of(a, b, c), 1000, 1000).byRule()).containsOnlyKeys("B");
        assertThat(OrderStage.apply(List.of(c, a), 1000, 1000).byRule()).containsOnlyKeys("A");
    }

    @Test
    void stackedPercentagesAreRoundedOnceNotPerRule() {
        // On net 5: 10% = 0.5 and 10% = 0.5. Rounded separately that is 1 + 1 = 2; combined 20% of 5 = 1.
        Rule p1 = orderPercent("P1", 0, 1000);
        Rule p2 = orderPercent("P2", 0, 1000);

        OrderDiscount d = OrderStage.apply(List.of(p1, p2), 5, 5);

        assertThat(d.totalMinor()).isEqualTo(1);
        assertThat(d.byRule().values().stream().mapToLong(Long::longValue).sum()).isEqualTo(1);
    }

    @Test
    void discountNeverExceedsNet() {
        OrderDiscount d = OrderStage.apply(List.of(orderAmount("BIG", 0, 5000), orderPercent("P", 0, 5000)), 3000, 3000);

        assertThat(d.totalMinor()).isEqualTo(3000);
        assertThat(d.byRule().values().stream().mapToLong(Long::longValue).sum()).isEqualTo(3000);
    }

    @Property
    void finalTotalNeverFallsWhenItemLevelNetRises(
            @ForAll("orderRules") List<Rule> rules,
            @ForAll @LongRange(min = 0, max = 500_000) long net) {
        long gross = 1_000_000;  // above every generated threshold, so only net varies

        long totalAtNet = net - OrderStage.apply(rules, gross, net).totalMinor();
        long totalAtNetPlusOne = (net + 1) - OrderStage.apply(rules, gross, net + 1).totalMinor();

        assertThat(totalAtNetPlusOne).isGreaterThanOrEqualTo(totalAtNet);
    }

    @Property
    void ruleSharesAlwaysSumToTheOrderDiscount(
            @ForAll("orderRules") List<Rule> rules,
            @ForAll @LongRange(min = 0, max = 500_000) long net) {
        OrderDiscount d = OrderStage.apply(rules, 1_000_000, net);

        assertThat(d.byRule().values().stream().mapToLong(Long::longValue).sum()).isEqualTo(d.totalMinor());
        assertThat(d.totalMinor()).isBetween(0L, net);
    }

    @Provide
    Arbitrary<List<Rule>> orderRules() {
        Arbitrary<Rule> rule = Combinators.combine(
                Arbitraries.integers().between(0, 9_999),             // id suffix
                Arbitraries.of("G1", "G2", "G3", "NONE"),
                Arbitraries.integers().between(1, 5_000),             // basis points
                Arbitraries.longs().between(1, 2_000),                // fixed amount
                Arbitraries.of(true, false)                           // percentage or fixed
        ).as((n, group, bp, amount, isPercent) -> {
            Rule r = isPercent ? orderPercent("R" + n, 0, bp) : orderAmount("R" + n, 0, amount);
            return group.equals("NONE") ? r : inGroup(r, group);
        });
        return rule.list().ofMinSize(1).ofMaxSize(5).uniqueElements(Rule::id);
    }
}
