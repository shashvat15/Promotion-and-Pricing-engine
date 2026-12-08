package com.aptos.promo.api;

import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.model.CartLine;

import java.util.List;

/** POST /quotes body. Boxed types so a missing field is reported by {@link CartValidator}, not defaulted to 0. */
public record QuoteRequest(String customerId, String branchId, String currency, List<Line> lines) {

    public record Line(String sku, String category, Long unitPriceMinor, Integer quantity) {
    }

    /** Only call after {@link CartValidator#validate} found no errors. */
    Cart toCart() {
        return new Cart(customerId, branchId, currency,
                lines.stream().map(l -> new CartLine(l.sku(), l.category(), l.unitPriceMinor(), l.quantity())).toList());
    }
}
