package com.aptos.promo.golden;

import com.aptos.promo.pricing.compile.CompiledRuleSet;
import com.aptos.promo.pricing.compile.RuleCompiler;
import com.aptos.promo.pricing.core.LineResult;
import com.aptos.promo.pricing.core.PricingEngine;
import com.aptos.promo.pricing.core.PricingResult;
import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.model.CartLine;
import com.aptos.promo.pricing.model.CustomerContext;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.UnitPool;
import com.aptos.promo.pricing.solve.BranchAndBoundSolver;
import com.aptos.promo.pricing.solve.BruteForceSolver;
import com.aptos.promo.pricing.solve.CandidateGenerator;
import com.aptos.promo.pricing.solve.GreedySolver;
import com.aptos.promo.pricing.solve.OrderStage;
import com.aptos.promo.pricing.trace.AppliedRule;
import com.aptos.promo.pricing.trace.RejectedRule;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs every cart in harness/golden/. Each expected value is written by hand in the file and
 * checked three ways: the engine must produce it, the brute-force oracle must agree it is the
 * optimum, and for greedy traps the greedy baseline must produce the (worse) value stated.
 */
class GoldenPackTest {

    private static final Path PACK = Path.of("..", "harness", "golden");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final PricingEngine ENGINE = new PricingEngine(BranchAndBoundSolver.DEFAULT_NODE_BUDGET);

    static List<Path> carts() throws IOException {
        try (var files = Files.list(PACK)) {
            return files.filter(p -> p.toString().endsWith(".json")).sorted().toList();
        }
    }

    @Test
    void packHasFortyCartsWithAtLeastEightGreedyTraps() throws IOException {
        List<Path> carts = carts();
        long traps = 0;
        for (Path p : carts) {
            if (JSON.readTree(p.toFile()).path("greedyIsWrong").asBoolean()) {
                traps++;
            }
        }
        assertThat(carts).hasSize(40);
        assertThat(traps).isGreaterThanOrEqualTo(8);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("carts")
    void cartPricesAsExpected(Path file) throws IOException {
        Golden g = Golden.read(JSON.readTree(file.toFile()));
        JsonNode expected = g.expected;

        PricingResult r = ENGINE.price(g.rules, g.cart, g.context, g.quoteTime, g.excluded).result();

        assertThat(r.trace().searchTruncated()).as("the search must complete: a golden answer is proven optimal").isFalse();
        assertThat(r.totalMinor()).as("total").isEqualTo(expected.get("totalMinor").asLong());
        assertThat(r.discountMinor()).as("discount").isEqualTo(r.grossMinor() - expected.get("totalMinor").asLong());
        assertApplied(r, expected.get("applied"));
        assertThat(r.trace().rejected()).as("rejected").containsExactlyElementsOf(rejected(expected.get("rejected")));
        if (expected.has("lines")) {
            assertLines(r, expected.get("lines"));
        }

        assertThat(oracleTotal(g)).as("brute-force optimum").isEqualTo(expected.get("totalMinor").asLong());
        if (g.greedyIsWrong) {
            long greedy = greedyTotal(g);
            assertThat(greedy).as("greedy total").isEqualTo(expected.get("greedyTotalMinor").asLong());
            assertThat(greedy).as("greedy must be worse on a trap cart").isGreaterThan(r.totalMinor());
        }
    }

    private static void assertApplied(PricingResult r, JsonNode expected) {
        List<AppliedRule> actual = r.trace().applied();
        assertThat(actual).as("applied rules").hasSize(expected.size());
        for (int i = 0; i < expected.size(); i++) {
            JsonNode e = expected.get(i);
            assertThat(actual.get(i).rule()).as("applied[%d].rule", i).isEqualTo(e.get("rule").asText());
            assertThat(actual.get(i).saving()).as("applied[%d].saving", i).isEqualTo(e.get("saving").asLong());
            if (e.has("units")) {
                assertThat(actual.get(i).units()).as("applied[%d].units", i).containsExactlyElementsOf(strings(e.get("units")));
            }
        }
    }

    private static void assertLines(PricingResult r, JsonNode expected) {
        for (JsonNode e : expected) {
            LineResult line = r.lines().stream().filter(l -> l.sku().equals(e.get("sku").asText())).findFirst().orElseThrow();
            if (e.has("itemDiscountMinor")) {
                assertThat(line.itemDiscountMinor()).as(line.sku() + " item discount").isEqualTo(e.get("itemDiscountMinor").asLong());
            }
            if (e.has("orderDiscountShareMinor")) {
                assertThat(line.orderDiscountShareMinor()).as(line.sku() + " order share")
                        .isEqualTo(e.get("orderDiscountShareMinor").asLong());
            }
        }
    }

    // ---- independent oracle: own eligibility filter, brute force over items, order stage on the result

    private static long oracleTotal(Golden g) {
        return totalWith(g, BruteForceSolver.solve(g.pool(), g.candidates()).savingMinor());
    }

    private static long greedyTotal(Golden g) {
        return totalWith(g, GreedySolver.solve(g.pool(), g.candidates()).savingMinor());
    }

    private static long totalWith(Golden g, long itemSaving) {
        long gross = g.pool().grossMinor();
        long net = gross - itemSaving;
        return net - OrderStage.apply(g.eligible(g.rules.orderRules()), gross, net).totalMinor();
    }

    private static List<RejectedRule> rejected(JsonNode array) {
        List<RejectedRule> list = new ArrayList<>();
        array.forEach(n -> list.add(new RejectedRule(n.get("rule").asText(), n.get("reason").asText())));
        return list;
    }

    private static List<String> strings(JsonNode array) {
        List<String> list = new ArrayList<>();
        array.forEach(n -> list.add(n.asText()));
        return list;
    }

    /** One golden file, with defaults: version 1, December 2026 with no visits, no used limits. */
    private record Golden(CompiledRuleSet rules, Cart cart, CustomerContext context, Instant quoteTime,
                          SortedSet<String> excluded, boolean greedyIsWrong, JsonNode expected) {

        static Golden read(JsonNode g) {
            JsonNode c = g.get("cart");
            List<CartLine> lines = new ArrayList<>();
            c.get("lines").forEach(l -> lines.add(new CartLine(l.get("sku").asText(), l.get("category").asText(),
                    l.get("unitPriceMinor").asLong(), l.get("quantity").asInt())));
            JsonNode ctx = g.path("context");
            CustomerContext context = new CustomerContext(YearMonth.parse(ctx.path("month").asText("2026-12")),
                    ctx.path("confirmedOrdersThisMonth").asInt(0), new TreeSet<>(strings(ctx.path("usedLimitKeys"))));
            return new Golden(
                    RuleCompiler.compile(g.path("version").asLong(1), g.get("ruleSet").toString()),
                    new Cart("golden", "golden", "INR", lines),
                    context,
                    Instant.parse(g.path("quoteTime").asText("2026-12-08T10:00:00Z")),
                    new TreeSet<>(strings(g.path("excludedRuleIds"))),
                    g.path("greedyIsWrong").asBoolean(false),
                    g.get("expected"));
        }

        UnitPool pool() {
            return UnitPool.of(cart);
        }

        /** Re-derived here on purpose, not taken from the engine's trace. */
        List<Rule> eligible(List<Rule> candidates) {
            return candidates.stream()
                    .filter(r -> r.conditions().stream().allMatch(cond -> cond.holds(context, quoteTime)))
                    .filter(r -> !excluded.contains(r.id()))
                    .filter(r -> r.limitKey() == null || !context.usedLimitKeys().contains(r.limitKey()))
                    .toList();
        }

        List<Application> candidates() {
            return eligible(rules.itemRulesFor(pool())).stream()
                    .flatMap(r -> CandidateGenerator.generate(r, pool()).applications().stream())
                    .toList();
        }
    }
}
