package com.aptos.promo.pricing.money;

/** Integer rounding for non-negative minor-unit amounts. */
public final class Rounding {

    public static final long BASIS_POINTS_PER_WHOLE = 10_000;

    private Rounding() {
    }

    /** {@code amount × basisPoints / 10000}, rounded half-up to one minor unit. */
    public static long percentOf(long amount, long basisPoints) {
        return roundHalfUp(Math.multiplyExact(amount, basisPoints), BASIS_POINTS_PER_WHOLE);
    }

    /** {@code numerator / denominator} rounded half-up; both must be non-negative. */
    public static long roundHalfUp(long numerator, long denominator) {
        if (numerator < 0 || denominator <= 0) {
            throw new IllegalArgumentException("expected numerator >= 0 and denominator > 0");
        }
        // Adding half the denominator before truncating rounds .5 upwards.
        return Math.addExact(numerator, denominator / 2) / denominator;
    }
}
