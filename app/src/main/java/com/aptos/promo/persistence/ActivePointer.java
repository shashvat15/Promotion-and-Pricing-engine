package com.aptos.promo.persistence;

import java.time.Instant;

/**
 * The active_rule_set row. Which of the two versions is in force for a request is decided per
 * request on the database clock (D43): {@code versionId} from {@code effectiveAt}, else {@code previousVersionId}.
 */
public record ActivePointer(long versionId, long previousVersionId, Instant effectiveAt) {
}
