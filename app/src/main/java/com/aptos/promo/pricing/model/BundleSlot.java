package com.aptos.promo.pricing.model;

/** One part of a bundle: {@code count} units from {@code scope}. */
public record BundleSlot(Scope scope, int count) {
}
