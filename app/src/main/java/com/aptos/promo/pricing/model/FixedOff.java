package com.aptos.promo.pricing.model;

/** Per-unit fixed amount off, capped at the unit price. */
public record FixedOff(long amountMinor) implements Benefit {
    public String type() {
        return "FIXED_OFF";
    }
}
