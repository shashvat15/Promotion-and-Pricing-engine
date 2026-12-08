package com.aptos.promo.pricing.model;

import java.util.List;

/** What a rule touches: a unit matches if its SKU or its category is listed. Lists are sorted. */
public record Scope(List<String> skus, List<String> categories) {

    public Scope {
        skus = skus.stream().sorted().toList();
        categories = categories.stream().sorted().toList();
    }

    public boolean matches(String sku, String category) {
        return skus.contains(sku) || categories.contains(category);
    }

    public boolean isEmpty() {
        return skus.isEmpty() && categories.isEmpty();
    }
}
