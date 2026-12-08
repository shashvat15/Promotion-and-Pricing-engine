package com.aptos.promo.pricing.model;

/**
 * Order-level discount when the gross subtotal reaches {@code minGrossMinor}.
 * Exactly one of {@code amountMinor} and {@code basisPoints} is non-zero (checked by the validator).
 */
public record OrderThreshold(long minGrossMinor, long amountMinor, int basisPoints) implements Benefit {
    public String type() {
        return "ORDER_THRESHOLD";
    }
}
