package com.aptos.promo.pricing.core;

import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.model.CartLine;
import com.aptos.promo.pricing.trace.AppliedRule;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Last check before a price leaves the core. Checks the money adds up, no line goes negative,
 * and no unit is discounted by two promotions. A violation means a bug, so it throws: a wrong
 * price is never returned.
 */
public final class InvariantGuard {

    private InvariantGuard() {
    }

    public static void check(Cart cart, PricingResult r) {
        List<CartLine> cartLines = cart.lines();
        List<LineResult> lines = r.lines();
        if (lines.size() != cartLines.size()) {
            fail("lines do not match the cart: " + lines.size() + " vs " + cartLines.size());
        }
        long gross = 0;
        long lineDiscounts = 0;
        for (int i = 0; i < lines.size(); i++) {
            LineResult l = lines.get(i);
            CartLine c = cartLines.get(i);
            if (!l.sku().equals(c.sku()) || l.quantity() != c.quantity()
                    || l.grossMinor() != Math.multiplyExact(c.unitPriceMinor(), c.quantity())) {
                fail("lines do not match the cart at " + c.sku());
            }
            if (l.itemDiscountMinor() < 0 || l.orderDiscountShareMinor() < 0 || l.netMinor() < 0
                    || l.netMinor() != l.grossMinor() - l.itemDiscountMinor() - l.orderDiscountShareMinor()) {
                fail("line " + l.sku() + " has a negative or inconsistent amount");
            }
            gross += l.grossMinor();
            lineDiscounts += l.itemDiscountMinor() + l.orderDiscountShareMinor();
        }
        if (gross != r.grossMinor()) {
            fail("gross " + r.grossMinor() + " is not the sum of line gross " + gross);
        }
        if (lineDiscounts != r.discountMinor()) {
            fail("line discounts sum to " + lineDiscounts + " but the discount is " + r.discountMinor());
        }
        if (r.totalMinor() != r.grossMinor() - r.discountMinor()) {
            fail("total " + r.totalMinor() + " is not gross " + r.grossMinor() + " minus discount " + r.discountMinor());
        }

        Set<String> used = new TreeSet<>();
        long appliedSavings = 0;
        for (AppliedRule a : r.trace().applied()) {
            for (String unit : a.units()) {
                if (!used.add(unit)) {
                    fail("unit " + unit + " is used by two promotions");
                }
            }
            appliedSavings += a.saving();
        }
        if (appliedSavings != r.discountMinor()) {
            fail("applied savings " + appliedSavings + " do not equal the discount " + r.discountMinor());
        }
    }

    private static void fail(String message) {
        throw new InvariantViolationException(message);
    }
}
