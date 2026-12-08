package com.aptos.promo.pricing.compile;

import com.aptos.promo.pricing.model.BundlePrice;
import com.aptos.promo.pricing.model.BuyXGetY;
import com.aptos.promo.pricing.model.FixedOff;
import com.aptos.promo.pricing.model.Level;
import com.aptos.promo.pricing.model.NthVisitInMonth;
import com.aptos.promo.pricing.model.OrderThreshold;
import com.aptos.promo.pricing.model.PercentOff;
import com.aptos.promo.pricing.model.Rule;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class RuleCompilerTest {

    private static final String ALL_TYPES = """
            {"rules": [
              {"id": "R-SHIRT-40", "limitKey": "shirt-promo", "priority": 50, "exclusivityGroup": "APPAREL",
               "level": "ITEM", "scope": {"categories": ["shirts"], "skus": []},
               "conditions": [{"type": "NTH_VISIT_IN_MONTH", "n": 3}],
               "benefit": {"type": "PERCENT_OFF", "basisPoints": 4000},
               "limit": {"type": "ONCE_PER_CUSTOMER_PER_DAYS", "days": 30}},
              {"id": "R-CAP-100", "priority": 10, "level": "ITEM", "scope": {"skus": ["cap"]},
               "benefit": {"type": "FIXED_OFF", "amountMinor": 100}},
              {"id": "R-B2G1", "priority": 20, "level": "ITEM",
               "benefit": {"type": "BUY_X_GET_Y",
                           "buy": {"scope": {"categories": ["shirts"]}, "count": 2},
                           "get": {"scope": {"skus": ["cap"]}, "count": 1}}},
              {"id": "R-COMBO", "priority": 30, "level": "ITEM",
               "benefit": {"type": "BUNDLE_PRICE", "bundlePriceMinor": 2500,
                           "items": [{"scope": {"skus": ["shirt"]}, "count": 1},
                                     {"scope": {"skus": ["cap"]}, "count": 1}]}},
              {"id": "R-ORDER-10", "priority": 5, "level": "ORDER",
               "benefit": {"type": "ORDER_THRESHOLD", "minGrossMinor": 10000, "basisPoints": 1000}}
            ]}
            """;

    @Test
    void compilesEveryBenefitTypeConditionAndLimit() {
        CompiledRuleSet set = RuleCompiler.compile(12, ALL_TYPES);

        assertThat(set.versionId()).isEqualTo(12);
        assertThat(List.of("R-SHIRT-40", "R-CAP-100", "R-B2G1", "R-COMBO", "R-ORDER-10")).allSatisfy(id -> assertThat(set.rule(id)).isPresent());

        Rule shirt = set.rule("R-SHIRT-40").orElseThrow();
        assertThat(shirt.benefit()).isEqualTo(new PercentOff(4000));
        assertThat(shirt.conditions()).containsExactly(new NthVisitInMonth(3));
        assertThat(shirt.limit().days()).isEqualTo(30);
        assertThat(shirt.limitKey()).isEqualTo("shirt-promo");
        assertThat(shirt.exclusivityGroup()).isEqualTo("APPAREL");

        assertThat(set.rule("R-CAP-100").orElseThrow().benefit()).isEqualTo(new FixedOff(100));
        assertThat(set.rule("R-B2G1").orElseThrow().benefit()).isInstanceOf(BuyXGetY.class);
        assertThat(((BundlePrice) set.rule("R-COMBO").orElseThrow().benefit()).slots()).hasSize(2);
        assertThat(set.rule("R-ORDER-10").orElseThrow().benefit()).isEqualTo(new OrderThreshold(10000, 0, 1000));
        assertThat(set.orderRules()).extracting(Rule::level).containsOnly(Level.ORDER);
    }

    @Test
    void malformedJsonIsRejected() {
        InvalidRuleSetException e = catchThrowableOfType(InvalidRuleSetException.class,
                () -> RuleCompiler.compile(1, "{\"rules\": ["));

        assertThat(e.errors()).singleElement().asString().startsWith("$: invalid JSON");
    }

    @Test
    void everyStructuralErrorIsReportedAtOnceWithItsPath() {
        String json = """
                {"rules": [
                  {"id": "A", "priority": 1, "level": "ITEM", "scope": {"skus": ["x"]},
                   "benefit": {"type": "HALF_PRICE"}},
                  {"id": "B", "level": "ITEM", "scope": {"skus": ["x"]},
                   "benefit": {"type": "PERCENT_OFF", "basisPoints": 12.5}},
                  {"id": "C", "priority": 1, "level": "ITEM", "scope": {"skus": ["x"]}, "colour": "red",
                   "benefit": {"type": "FIXED_OFF", "amountMinor": 100}}
                ]}
                """;

        InvalidRuleSetException e = catchThrowableOfType(InvalidRuleSetException.class,
                () -> RuleCompiler.compile(1, json));

        assertThat(e.errors()).containsExactly(
                "rules[0].benefit.type: unknown benefit type 'HALF_PRICE'",
                "rules[1].priority: required",
                "rules[1].benefit.basisPoints: must be an integer",
                "rules[2].colour: unknown field");
    }

    @Test
    void semanticErrorsAreReportedPerRule() {
        String json = """
                {"rules": [
                  {"id": "P", "priority": 1, "level": "ITEM", "scope": {"skus": ["x"]},
                   "benefit": {"type": "PERCENT_OFF", "basisPoints": 15000}},
                  {"id": "P", "priority": 1, "level": "ITEM", "scope": {"skus": ["x"]},
                   "benefit": {"type": "FIXED_OFF", "amountMinor": 100}},
                  {"id": "BIG", "priority": 1, "level": "ITEM",
                   "benefit": {"type": "BUY_X_GET_Y",
                               "buy": {"scope": {"skus": ["x"]}, "count": 5},
                               "get": {"scope": {"skus": ["x"]}, "count": 2}}},
                  {"id": "LIM", "priority": 1, "level": "ITEM", "scope": {"skus": ["x"]},
                   "benefit": {"type": "FIXED_OFF", "amountMinor": 100},
                   "limit": {"type": "ONCE_PER_CUSTOMER_PER_DAYS", "days": 30}},
                  {"id": "LVL", "priority": 1, "level": "ITEM",
                   "benefit": {"type": "ORDER_THRESHOLD", "minGrossMinor": 0, "amountMinor": 100}},
                  {"id": "BOTH", "priority": 1, "level": "ORDER",
                   "benefit": {"type": "ORDER_THRESHOLD", "minGrossMinor": 0, "amountMinor": 100, "basisPoints": 100}}
                ]}
                """;

        InvalidRuleSetException e = catchThrowableOfType(InvalidRuleSetException.class,
                () -> RuleCompiler.compile(1, json));

        assertThat(e.errors()).containsExactly(
                "rules[0] (P): basisPoints must be between 1 and 10000",
                "rules[1] (P): duplicate rule id",
                "rules[2] (BIG): buy.count + get.count must be at most 6",
                "rules[3] (LIM): limit and limitKey must be given together",
                "rules[4] (LVL): ORDER_THRESHOLD requires level ORDER",
                "rules[5] (BOTH): exactly one of amountMinor and basisPoints must be positive");
    }

    @Test
    void limitWindowsFromOneDayToAYearAreAccepted() {
        String rule = """
                {"rules": [{"id": "L", "limitKey": "k", "priority": 0, "level": "ITEM", "scope": {"skus": ["x"]},
                  "benefit": {"type": "FIXED_OFF", "amountMinor": 100}, "limit": {"type": "ONCE_PER_CUSTOMER_PER_DAYS", "days": %d}}]}""";

        assertThat(RuleCompiler.compile(1, rule.formatted(7)).rule("L").orElseThrow().limit().days()).isEqualTo(7);
        assertThat(RuleCompiler.compile(1, rule.formatted(365)).rule("L")).isPresent();
        assertThatThrownBy(() -> RuleCompiler.compile(1, rule.formatted(0))).hasMessageContaining("limit.days must be between 1 and 365");
        assertThatThrownBy(() -> RuleCompiler.compile(1, rule.formatted(366))).hasMessageContaining("limit.days must be between 1 and 365");
    }

    @Test
    void anExclusivityGroupCannotMixItemAndOrderRules() {
        String json = """
                {"rules": [
                  {"id": "I", "priority": 1, "exclusivityGroup": "G", "level": "ITEM", "scope": {"skus": ["x"]},
                   "benefit": {"type": "FIXED_OFF", "amountMinor": 100}},
                  {"id": "O", "priority": 1, "exclusivityGroup": "G", "level": "ORDER",
                   "benefit": {"type": "ORDER_THRESHOLD", "minGrossMinor": 0, "amountMinor": 100}}
                ]}
                """;

        assertThatThrownBy(() -> RuleCompiler.compile(1, json))
                .isInstanceOf(InvalidRuleSetException.class)
                .extracting(t -> ((InvalidRuleSetException) t).errors())
                .asList()
                .containsExactly("exclusivityGroup G: mixes ITEM and ORDER rules");
    }

    @Test
    void anEmptyRuleSetIsValid() {
        CompiledRuleSet empty = RuleCompiler.compile(0, "{\"rules\": []}");
        assertThat(empty.orderRules()).isEmpty();
        assertThat(empty.rule("anything")).isEmpty();
    }
}
