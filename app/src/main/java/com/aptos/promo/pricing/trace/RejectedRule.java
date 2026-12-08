package com.aptos.promo.pricing.trace;

/** A rule that was considered and not applied, with the reason (see {@link RejectionReason}). */
public record RejectedRule(String rule, String reason) {
}
