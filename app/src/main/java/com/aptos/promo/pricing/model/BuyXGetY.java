package com.aptos.promo.pricing.model;

/**
 * Buy {@code buyCount} units from {@code buyScope}, get {@code getCount} units from
 * {@code getScope}; the cheapest {@code getCount} get-eligible units in the application are free.
 */
public record BuyXGetY(Scope buyScope, int buyCount, Scope getScope, int getCount) implements Benefit {
    public String type() {
        return "BUY_X_GET_Y";
    }
}
