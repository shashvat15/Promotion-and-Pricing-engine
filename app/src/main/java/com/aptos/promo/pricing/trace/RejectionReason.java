package com.aptos.promo.pricing.trace;

/** The reasons a considered rule can be rejected. Two carry a detail after a colon. */
public final class RejectionReason {

    /** Matched and eligible, but the best solution does not use it. */
    public static final String WORSE_TOTAL = "WORSE_TOTAL";
    /** Order-level rule whose minimum gross subtotal is not reached. */
    public static final String THRESHOLD_NOT_MET = "THRESHOLD_NOT_MET";
    /** Once-per-N-days limit already used, held by another redemption, or excluded after a lost claim. */
    public static final String CUSTOMER_LIMIT_REACHED = "CUSTOMER_LIMIT_REACHED";
    /** Too few qualifying units to fill the bundle or buy X get Y (D12). */
    public static final String INSUFFICIENT_UNITS = "INSUFFICIENT_UNITS";

    private RejectionReason() {
    }

    /** Another rule in the same exclusivity group was applied. */
    public static String exclusiveWith(String appliedRuleId) {
        return "EXCLUSIVE_WITH:" + appliedRuleId;
    }

    /** A condition failed, e.g. CONDITION_NOT_MET:NTH_VISIT_IN_MONTH. */
    public static String conditionNotMet(String conditionType) {
        return "CONDITION_NOT_MET:" + conditionType;
    }
}
