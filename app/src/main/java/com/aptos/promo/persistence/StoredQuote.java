package com.aptos.promo.persistence;

import com.aptos.promo.pricing.core.LineResult;
import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.trace.Trace;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A quote row: the inputs to replay it (version, cart, context, quote time, node budget) and the
 * result it produced.
 */
public record StoredQuote(UUID quoteId, long versionId, String engineVersion, long nodeBudget, Instant quotedAt,
                          Cart cart, StoredContext context, long totalMinor, long discountMinor, List<LineResult> lines,
                          Trace trace, String resultSha256) {
}
