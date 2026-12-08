package com.aptos.promo.checker;

/** One invariant's verdict: how many things were checked and how many broke it. */
record Result(String invariant, long checked, long violations, String detail) {

    boolean passed() {
        return violations == 0 && checked > 0;
    }

    String line() {
        return "%s  %-62s checked %,d, violations %,d%s".formatted(passed() ? "PASS" : "FAIL", invariant, checked,
                violations, checked == 0 ? "  (nothing to check: not proven)" : detail.isEmpty() ? "" : "  (" + detail + ")");
    }
}
