package com.aptos.promo.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Request checks before pricing; every problem is reported at once with its field path. */
final class CartValidator {

    static final int MAX_LINES = 100;

    private CartValidator() {
    }

    static List<String> validate(QuoteRequest r) {
        List<String> errors = new ArrayList<>();
        if (blank(r.customerId())) {
            errors.add("customerId: required");
        }
        if (blank(r.branchId())) {
            errors.add("branchId: required");
        }
        if (r.currency() == null || !r.currency().matches("[A-Z]{3}")) {
            errors.add("currency: must be a 3-letter ISO code");
        }
        if (r.lines() == null || r.lines().isEmpty() || r.lines().size() > MAX_LINES) {
            errors.add("lines: must have between 1 and " + MAX_LINES + " lines");
            return errors;
        }
        Set<String> skus = new TreeSet<>();
        for (int i = 0; i < r.lines().size(); i++) {
            QuoteRequest.Line l = r.lines().get(i);
            String p = "lines[" + i + "].";
            if (l == null) {
                errors.add("lines[" + i + "]: required");
                continue;
            }
            if (blank(l.sku())) {
                errors.add(p + "sku: required");
            } else if (!skus.add(l.sku())) {
                errors.add(p + "sku: " + l.sku() + " appears on more than one line");   // D14
            }
            if (blank(l.category())) {
                errors.add(p + "category: required");
            }
            if (l.unitPriceMinor() == null || l.unitPriceMinor() < 0) {
                errors.add(p + "unitPriceMinor: must be zero or more");
            }
            if (l.quantity() == null || l.quantity() < 1) {
                errors.add(p + "quantity: must be at least 1");
            }
        }
        return errors;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
