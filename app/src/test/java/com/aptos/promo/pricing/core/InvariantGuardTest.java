package com.aptos.promo.pricing.core;

import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.trace.AppliedRule;
import com.aptos.promo.pricing.trace.Trace;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.aptos.promo.pricing.TestRules.line;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Hand-built broken results: the guard must refuse every one of them. */
class InvariantGuardTest {

    private static final Cart CART = new Cart("c", "b", "INR",
            List.of(line("shirt", "shirts", 2000, 2), line("cap", "hats", 1000, 1)));

    private static Trace trace(AppliedRule... applied) {
        return new Trace(List.of(applied), List.of(), 1, PricingEngine.ENGINE_VERSION, false);
    }

    private static LineResult shirt(long item, long order) {
        return new LineResult("shirt", 2, 4000, item, order, 4000 - item - order, List.of("shirt#1", "shirt#2"));
    }

    private static LineResult cap(long item, long order) {
        return new LineResult("cap", 1, 1000, item, order, 1000 - item - order, List.of("cap#1"));
    }

    private static PricingResult result(long discount, List<LineResult> lines, Trace trace) {
        return new PricingResult(1, PricingEngine.ENGINE_VERSION, 5000, discount, 5000 - discount, lines, trace);
    }

    @Test
    void aConsistentResultPasses() {
        PricingResult ok = result(1600, List.of(shirt(1600, 0), cap(0, 0)),
                trace(new AppliedRule("Y", List.of("shirt#1", "shirt#2"), 1600)));

        assertThatCode(() -> InvariantGuard.check(CART, ok)).doesNotThrowAnyException();
    }

    @Test
    void lineDiscountsThatDoNotAddUpAreRefused() {
        PricingResult bad = result(1600, List.of(shirt(1599, 0), cap(0, 0)),
                trace(new AppliedRule("Y", List.of("shirt#1", "shirt#2"), 1600)));

        assertThatThrownBy(() -> InvariantGuard.check(CART, bad))
                .isInstanceOf(InvariantViolationException.class).hasMessageContaining("line discounts");
    }

    @Test
    void aTotalThatIsNotGrossMinusDiscountIsRefused() {
        PricingResult bad = new PricingResult(1, PricingEngine.ENGINE_VERSION, 5000, 1600, 3500,
                List.of(shirt(1600, 0), cap(0, 0)), trace(new AppliedRule("Y", List.of("shirt#1", "shirt#2"), 1600)));

        assertThatThrownBy(() -> InvariantGuard.check(CART, bad))
                .isInstanceOf(InvariantViolationException.class).hasMessageContaining("total");
    }

    @Test
    void aNegativeLineIsRefused() {
        PricingResult bad = result(5000, List.of(shirt(4100, 0), cap(900, 0)),
                trace(new AppliedRule("Y", List.of("shirt#1", "shirt#2", "cap#1"), 5000)));
        // shirt nets to -100

        assertThatThrownBy(() -> InvariantGuard.check(CART, bad))
                .isInstanceOf(InvariantViolationException.class).hasMessageContaining("negative");
    }

    @Test
    void aUnitUsedByTwoPromotionsIsRefused() {
        PricingResult bad = result(1600, List.of(shirt(1600, 0), cap(0, 0)),
                trace(new AppliedRule("X", List.of("shirt#1"), 800), new AppliedRule("Y", List.of("shirt#1", "shirt#2"), 800)));

        assertThatThrownBy(() -> InvariantGuard.check(CART, bad))
                .isInstanceOf(InvariantViolationException.class).hasMessageContaining("shirt#1");
    }

    @Test
    void appliedSavingsThatDoNotMatchTheDiscountAreRefused() {
        PricingResult bad = result(1600, List.of(shirt(1600, 0), cap(0, 0)),
                trace(new AppliedRule("Y", List.of("shirt#1", "shirt#2"), 1500)));

        assertThatThrownBy(() -> InvariantGuard.check(CART, bad))
                .isInstanceOf(InvariantViolationException.class).hasMessageContaining("applied savings");
    }

    @Test
    void linesThatDoNotMatchTheCartAreRefused() {
        PricingResult bad = result(1600, List.of(shirt(1600, 0)),
                trace(new AppliedRule("Y", List.of("shirt#1", "shirt#2"), 1600)));

        assertThatThrownBy(() -> InvariantGuard.check(CART, bad))
                .isInstanceOf(InvariantViolationException.class).hasMessageContaining("lines");
    }
}
