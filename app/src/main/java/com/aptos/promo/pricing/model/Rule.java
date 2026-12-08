package com.aptos.promo.pricing.model;

import java.util.List;

/**
 * One promotion. {@code scope} is used by PERCENT_OFF and FIXED_OFF only; BUY_X_GET_Y and
 * BUNDLE_PRICE carry their scopes inside the benefit, and ORDER rules have none (empty scope).
 * {@code exclusivityGroup}, {@code limitKey} and {@code limit} may be null.
 */
public record Rule(String id, String limitKey, int priority, String exclusivityGroup,
                   Level level, Scope scope, List<Condition> conditions,
                   Benefit benefit, Limit limit) {

    public Rule {
        conditions = List.copyOf(conditions);
    }

    /** Every scope this rule can consume units from; used for indexing and component splitting. */
    public List<Scope> touchedScopes() {
        return switch (benefit) {
            case PercentOff p -> List.of(scope);
            case FixedOff f -> List.of(scope);
            case BuyXGetY b -> List.of(b.buyScope(), b.getScope());
            case BundlePrice b -> b.slots().stream().map(BundleSlot::scope).toList();
            case OrderThreshold o -> List.of();
        };
    }
}
