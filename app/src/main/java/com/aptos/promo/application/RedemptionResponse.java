package com.aptos.promo.application;

import com.aptos.promo.pricing.trace.Trace;

import java.time.Instant;
import java.util.UUID;

/** POST /redemptions response; stored as-is so a repeated Idempotency-Key gets exactly this back. */
public record RedemptionResponse(UUID redemptionId, String status, long totalMinor, Trace trace, Instant reservedUntil) {
}
