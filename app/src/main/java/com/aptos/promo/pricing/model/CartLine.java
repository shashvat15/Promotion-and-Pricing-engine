package com.aptos.promo.pricing.model;

public record CartLine(String sku, String category, long unitPriceMinor, int quantity) {
}
