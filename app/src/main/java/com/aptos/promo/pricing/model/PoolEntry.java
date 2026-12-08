package com.aptos.promo.pricing.model;

/** {@code count} identical units of one SKU at one unit price. */
public record PoolEntry(String sku, String category, long unitPriceMinor, int count) {
}
