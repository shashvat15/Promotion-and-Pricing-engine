package com.aptos.promo.pricing.core;

import java.util.List;

/**
 * One cart line after pricing. {@code netMinor = grossMinor - itemDiscountMinor - orderDiscountShareMinor};
 * a partial return of this line refunds {@code netMinor}.
 */
public record LineResult(String sku, int quantity, long grossMinor, long itemDiscountMinor,
                         long orderDiscountShareMinor, long netMinor, List<String> unitIds) {

    public LineResult {
        unitIds = List.copyOf(unitIds);
    }
}
