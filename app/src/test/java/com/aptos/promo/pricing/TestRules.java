package com.aptos.promo.pricing;

import com.aptos.promo.pricing.model.BundlePrice;
import com.aptos.promo.pricing.model.BundleSlot;
import com.aptos.promo.pricing.model.BuyXGetY;
import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.model.CartLine;
import com.aptos.promo.pricing.model.FixedOff;
import com.aptos.promo.pricing.model.Level;
import com.aptos.promo.pricing.model.OrderThreshold;
import com.aptos.promo.pricing.model.PercentOff;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.Scope;
import com.aptos.promo.pricing.model.UnitPool;

import java.util.List;

/** Short builders for rules and carts in tests. Defaults: priority 0, no group, no conditions, no limit. */
public final class TestRules {

    private static final Scope NONE = new Scope(List.of(), List.of());

    private TestRules() {
    }

    public static Scope skus(String... skus) {
        return new Scope(List.of(skus), List.of());
    }

    public static Scope categories(String... categories) {
        return new Scope(List.of(), List.of(categories));
    }

    public static Rule percent(String id, int basisPoints, Scope scope) {
        return item(id, scope, new PercentOff(basisPoints));
    }

    public static Rule fixed(String id, long amountMinor, Scope scope) {
        return item(id, scope, new FixedOff(amountMinor));
    }

    public static Rule buyXGetY(String id, Scope buy, int buyCount, Scope get, int getCount) {
        return item(id, NONE, new BuyXGetY(buy, buyCount, get, getCount));
    }

    public static Rule bundle(String id, long priceMinor, BundleSlot... slots) {
        return item(id, NONE, new BundlePrice(List.of(slots), priceMinor));
    }

    public static BundleSlot slot(Scope scope, int count) {
        return new BundleSlot(scope, count);
    }

    public static Rule orderAmount(String id, long minGrossMinor, long amountMinor) {
        return new Rule(id, null, 0, null, Level.ORDER, NONE, List.of(),
                new OrderThreshold(minGrossMinor, amountMinor, 0), null);
    }

    public static Rule orderPercent(String id, long minGrossMinor, int basisPoints) {
        return new Rule(id, null, 0, null, Level.ORDER, NONE, List.of(),
                new OrderThreshold(minGrossMinor, 0, basisPoints), null);
    }

    public static Rule inGroup(Rule r, String group) {
        return new Rule(r.id(), r.limitKey(), r.priority(), group, r.level(), r.scope(),
                r.conditions(), r.benefit(), r.limit());
    }

    public static Rule withPriority(Rule r, int priority) {
        return new Rule(r.id(), r.limitKey(), priority, r.exclusivityGroup(), r.level(), r.scope(),
                r.conditions(), r.benefit(), r.limit());
    }

    public static CartLine line(String sku, String category, long unitPriceMinor, int quantity) {
        return new CartLine(sku, category, unitPriceMinor, quantity);
    }

    public static UnitPool pool(CartLine... lines) {
        return UnitPool.of(new Cart("cust-1", "branch-1", "INR", List.of(lines)));
    }

    private static Rule item(String id, Scope scope, com.aptos.promo.pricing.model.Benefit benefit) {
        return new Rule(id, null, 0, null, Level.ITEM, scope, List.of(), benefit, null);
    }
}
