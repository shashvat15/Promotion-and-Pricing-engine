package com.aptos.promo.pricing.model;

import java.util.List;

public record Cart(String customerId, String branchId, String currency, List<CartLine> lines) {

    public Cart {
        lines = List.copyOf(lines);
    }
}
