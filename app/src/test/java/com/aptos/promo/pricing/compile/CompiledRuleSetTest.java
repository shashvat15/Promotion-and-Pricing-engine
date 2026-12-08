package com.aptos.promo.pricing.compile;

import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.model.CartLine;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.UnitPool;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CompiledRuleSetTest {

    private static final String RULES = """
            {"rules": [
              {"id": "Z-SHIRT-SKU", "priority": 1, "level": "ITEM", "scope": {"skus": ["shirt"]},
               "benefit": {"type": "FIXED_OFF", "amountMinor": 100}},
              {"id": "A-SHIRTS-CAT", "priority": 1, "level": "ITEM", "scope": {"categories": ["shirts"]},
               "benefit": {"type": "PERCENT_OFF", "basisPoints": 1000}},
              {"id": "M-BOTH", "priority": 1, "level": "ITEM", "scope": {"skus": ["shirt"], "categories": ["shirts"]},
               "benefit": {"type": "PERCENT_OFF", "basisPoints": 500}},
              {"id": "B-SHOES", "priority": 1, "level": "ITEM", "scope": {"categories": ["shoes"]},
               "benefit": {"type": "PERCENT_OFF", "basisPoints": 500}},
              {"id": "C-B1G1-CAP", "priority": 1, "level": "ITEM",
               "benefit": {"type": "BUY_X_GET_Y",
                           "buy": {"scope": {"skus": ["boot"]}, "count": 1},
                           "get": {"scope": {"skus": ["cap"]}, "count": 1}}},
              {"id": "O-1", "priority": 1, "level": "ORDER",
               "benefit": {"type": "ORDER_THRESHOLD", "minGrossMinor": 0, "amountMinor": 100}}
            ]}
            """;

    @Test
    void selectsOnlyRulesThatTouchTheCartsSkusOrCategoriesOnceEachSortedById() {
        CompiledRuleSet set = RuleCompiler.compile(1, RULES);
        UnitPool pool = UnitPool.of(new Cart("c", "b", "INR", List.of(
                new CartLine("shirt", "shirts", 2000, 2),
                new CartLine("cap", "hats", 1000, 1))));

        List<Rule> selected = set.itemRulesFor(pool);

        // B-SHOES touches nothing in the cart; C-B1G1-CAP touches the cap through its get scope.
        assertThat(selected).extracting(Rule::id)
                .containsExactly("A-SHIRTS-CAT", "C-B1G1-CAP", "M-BOTH", "Z-SHIRT-SKU");
    }

    @Test
    void orderRulesAreKeptApartFromTheItemIndex() {
        CompiledRuleSet set = RuleCompiler.compile(1, RULES);

        assertThat(set.orderRules()).extracting(Rule::id).containsExactly("O-1");
    }
}
