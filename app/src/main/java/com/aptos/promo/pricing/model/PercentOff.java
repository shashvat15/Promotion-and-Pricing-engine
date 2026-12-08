package com.aptos.promo.pricing.model;

/** Per-unit percentage off every unit in the rule's scope. */
public record PercentOff(int basisPoints) implements Benefit {
    public String type() {
        return "PERCENT_OFF";
    }
}
