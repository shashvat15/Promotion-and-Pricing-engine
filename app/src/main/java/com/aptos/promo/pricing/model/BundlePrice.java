package com.aptos.promo.pricing.model;

import java.util.List;

/** All slots filled together cost {@code bundlePriceMinor}. */
public record BundlePrice(List<BundleSlot> slots, long bundlePriceMinor) implements Benefit {

    public BundlePrice {
        slots = List.copyOf(slots);
    }

    public String type() {
        return "BUNDLE_PRICE";
    }
}
