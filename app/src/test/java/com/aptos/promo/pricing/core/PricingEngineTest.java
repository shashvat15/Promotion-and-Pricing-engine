package com.aptos.promo.pricing.core;

import com.aptos.promo.pricing.compile.CompiledRuleSet;
import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.model.CartLine;
import com.aptos.promo.pricing.model.CustomerContext;
import com.aptos.promo.pricing.model.Limit;
import com.aptos.promo.pricing.model.NthVisitInMonth;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.solve.BranchAndBoundSolver;
import com.aptos.promo.pricing.trace.AppliedRule;
import com.aptos.promo.pricing.trace.RejectedRule;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

import static com.aptos.promo.pricing.TestRules.buyXGetY;
import static com.aptos.promo.pricing.TestRules.bundle;
import static com.aptos.promo.pricing.TestRules.categories;
import static com.aptos.promo.pricing.TestRules.fixed;
import static com.aptos.promo.pricing.TestRules.inGroup;
import static com.aptos.promo.pricing.TestRules.line;
import static com.aptos.promo.pricing.TestRules.orderAmount;
import static com.aptos.promo.pricing.TestRules.percent;
import static com.aptos.promo.pricing.TestRules.skus;
import static com.aptos.promo.pricing.TestRules.slot;
import static org.assertj.core.api.Assertions.assertThat;

class PricingEngineTest {

    private static final Instant QUOTE_TIME = Instant.parse("2026-12-08T10:00:00Z");
    private static final PricingEngine ENGINE = new PricingEngine(BranchAndBoundSolver.DEFAULT_NODE_BUDGET);

    private static CustomerContext noHistory() {
        return new CustomerContext(YearMonth.of(2026, 12), 0, new TreeSet<>());
    }

    private static Cart cart(CartLine... lines) {
        return new Cart("cust-1", "branch-4", "INR", List.of(lines));
    }

    private static PricingOutcome price(List<Rule> rules, Cart cart) {
        return ENGINE.price(new CompiledRuleSet(12, rules), cart, noHistory(), QUOTE_TIME, new TreeSet<>());
    }

    private static String reasonFor(PricingResult r, String ruleId) {
        return r.trace().rejected().stream().filter(x -> x.rule().equals(ruleId))
                .map(RejectedRule::reason).findFirst().orElse("not rejected");
    }

    @Test
    void workedExampleCostsThreeThousandFourHundredWithTheProblemsTraceShape() {
        PricingResult r = price(List.of(
                        buyXGetY("X", skus("shirt"), 2, skus("cap"), 1),
                        percent("Y", 4000, categories("shirts"))),
                cart(line("shirt", "shirts", 2000, 2), line("cap", "hats", 1000, 1))).result();

        assertThat(r.grossMinor()).isEqualTo(5000);
        assertThat(r.totalMinor()).isEqualTo(3400);
        assertThat(r.trace().applied()).containsExactly(new AppliedRule("Y", List.of("shirt#1", "shirt#2"), 1600));
        assertThat(r.trace().rejected()).containsExactly(new RejectedRule("X", "WORSE_TOTAL"));
        assertThat(r.trace().version()).isEqualTo(12);
        assertThat(r.trace().engineVersion()).isEqualTo(PricingEngine.ENGINE_VERSION);
        assertThat(r.trace().searchTruncated()).isFalse();
    }

    @Test
    void exclusivityGroupAppliesTheBetterRuleAndTracesTheOtherAsExclusive() {
        PricingResult r = price(List.of(
                        inGroup(percent("P", 1000, categories("shirts")), "G"),
                        inGroup(percent("Q", 1500, categories("shirts")), "G")),
                cart(line("shirt", "shirts", 2000, 2))).result();

        assertThat(r.trace().applied()).extracting(AppliedRule::rule).containsExactly("Q");
        assertThat(reasonFor(r, "P")).isEqualTo("EXCLUSIVE_WITH:Q");
        assertThat(r.totalMinor()).isEqualTo(3400);
    }

    @Test
    void everyRejectionReasonIsTraced() {
        Rule nthVisit = new Rule("N", null, 0, null, com.aptos.promo.pricing.model.Level.ITEM, skus("shirt"),
                List.of(new NthVisitInMonth(3)), new com.aptos.promo.pricing.model.FixedOff(100), null);
        Rule limited = new Rule("L", "promo-L", 0, null, com.aptos.promo.pricing.model.Level.ITEM, skus("shirt"),
                List.of(), new com.aptos.promo.pricing.model.FixedOff(100), new Limit(30));
        Rule excluded = fixed("E", 100, skus("shirt"));
        Rule needsThree = buyXGetY("B", skus("shirt"), 2, skus("shirt"), 1);
        Rule threshold = orderAmount("T", 1_000_000, 500);
        CustomerContext usedPromoL = new CustomerContext(YearMonth.of(2026, 12), 0, new TreeSet<>(Set.of("promo-L")));
        SortedSet<String> excludedIds = new TreeSet<>(Set.of("E"));

        PricingResult r = ENGINE.price(new CompiledRuleSet(1, List.of(nthVisit, limited, excluded, needsThree, threshold)),
                cart(line("shirt", "shirts", 2000, 2)), usedPromoL, QUOTE_TIME, excludedIds).result();

        assertThat(r.trace().applied()).isEmpty();
        assertThat(r.trace().rejected()).containsExactly(
                new RejectedRule("B", "INSUFFICIENT_UNITS"),
                new RejectedRule("E", "CUSTOMER_LIMIT_REACHED"),
                new RejectedRule("L", "CUSTOMER_LIMIT_REACHED"),
                new RejectedRule("N", "CONDITION_NOT_MET:NTH_VISIT_IN_MONTH"),
                new RejectedRule("T", "THRESHOLD_NOT_MET"));
        assertThat(r.totalMinor()).isEqualTo(4000);
    }

    @Test
    void orderDiscountIsSpreadExactlyAndAPartialReturnRefundsTheRightAmount() {
        PricingResult r = price(List.of(orderAmount("TEN-OFF", 0, 1000)),
                cart(line("a", "x", 1000, 1), line("b", "x", 1000, 1), line("c", "x", 1000, 1))).result();

        assertThat(r.lines()).extracting(LineResult::orderDiscountShareMinor).containsExactly(333L, 333L, 334L);
        assertThat(r.discountMinor()).isEqualTo(1000);
        LineResult returned = r.lines().get(2);
        assertThat(returned.netMinor()).isEqualTo(666);   // what returning that line refunds
    }

    @Test
    void bundleSavingIsSpreadOverItsUnitsInProportionToPrice() {
        // Shirt 2000 + cap 1000 for 2400: saving 600 splits 400 / 200 (D3), so returning the shirt claws back 400.
        PricingResult r = price(List.of(bundle("COMBO", 2400, slot(skus("shirt"), 1), slot(skus("cap"), 1))),
                cart(line("shirt", "shirts", 2000, 1), line("cap", "hats", 1000, 1))).result();

        assertThat(r.lines()).extracting(LineResult::sku, LineResult::itemDiscountMinor)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("shirt", 400L),
                        org.assertj.core.groups.Tuple.tuple("cap", 200L));
        assertThat(r.trace().applied()).containsExactly(new AppliedRule("COMBO", List.of("cap#1", "shirt#1"), 600));
    }

    @Test
    void linesComeBackInCartOrderWithStableUnitIds() {
        PricingResult r = price(List.of(percent("Y", 1000, categories("shirts"))),
                cart(line("zebra-tee", "shirts", 1000, 2), line("apple-tee", "shirts", 500, 1))).result();

        assertThat(r.lines()).extracting(LineResult::sku).containsExactly("zebra-tee", "apple-tee");
        assertThat(r.lines().get(0).unitIds()).containsExactly("zebra-tee#1", "zebra-tee#2");
        assertThat(r.trace().applied()).containsExactly(
                new AppliedRule("Y", List.of("apple-tee#1", "zebra-tee#1", "zebra-tee#2"), 250));
    }

    @Test
    void theSameCartPricedAThousandTimesGivesOneTraceAndOneHash() {
        List<Rule> rules = List.of(
                buyXGetY("X", categories("shirts"), 2, skus("cap"), 1),
                percent("Y", 4000, skus("shirt-a")),
                inGroup(fixed("P", 300, categories("shirts")), "G"),
                inGroup(fixed("Q", 300, categories("shirts")), "G"),
                orderAmount("O", 0, 250));
        Cart cart = cart(line("cap", "hats", 1000, 1), line("shirt-a", "shirts", 3000, 2), line("shirt-b", "shirts", 2000, 2));

        Set<String> jsons = new HashSet<>();
        Set<String> hashes = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            PricingOutcome out = price(rules, cart);
            jsons.add(out.canonicalJson());
            hashes.add(out.resultSha256());
        }

        assertThat(jsons).hasSize(1);
        assertThat(hashes).hasSize(1);
        assertThat(hashes.iterator().next()).matches("[0-9a-f]{64}");
    }

    @Test
    void canonicalJsonHasSortedKeysAndTheTraceFieldsFromTheProblemStatement() {
        String json = price(List.of(percent("Y", 4000, categories("shirts"))),
                cart(line("shirt", "shirts", 2000, 2))).canonicalJson();

        assertThat(json).contains("\"trace\":{\"applied\":[{\"rule\":\"Y\",\"saving\":1600,\"units\":[\"shirt#1\",\"shirt#2\"]}],"
                + "\"engineVersion\":\"" + PricingEngine.ENGINE_VERSION + "\",\"rejected\":[],\"searchTruncated\":false,\"version\":12}");
        assertThat(json).startsWith("{\"discountMinor\":1600,\"engineVersion\":");
    }

    @Test
    void aTruncatedSearchIsFlaggedInTheTrace() {
        PricingEngine tiny = new PricingEngine(0);

        PricingResult r = tiny.price(new CompiledRuleSet(1, List.of(
                        buyXGetY("X", skus("shirt"), 2, skus("cap"), 1),
                        percent("Y", 4000, categories("shirts")))),
                cart(line("shirt", "shirts", 2000, 2), line("cap", "hats", 1000, 1)),
                noHistory(), QUOTE_TIME, new TreeSet<>()).result();

        assertThat(r.trace().searchTruncated()).isTrue();
        assertThat(r.totalMinor()).isEqualTo(4000);   // greedy's answer: never worse than greedy
    }
}
