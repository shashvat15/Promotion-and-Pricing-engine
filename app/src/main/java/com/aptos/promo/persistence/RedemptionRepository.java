package com.aptos.promo.persistence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public class RedemptionRepository {

    /** What an Idempotency-Key already maps to. */
    public record ExistingRedemption(UUID requestedQuoteId, String responseJson) {
    }

    /** A redemption locked for confirm. {@code live} is "reserved_until > now()" on the database clock. */
    public record LockedRedemption(String status, boolean live, String customerId, String claimedLimitKeysJson,
                                   int claimedCount, String claimedVisitMonth, Integer claimedVisitSlot) {
    }

    /** The final state of a redemption, written in the same transaction that claimed its limits. */
    /** @param claimedVisitMonth and claimedVisitSlot are null when no Nth-visit slot was claimed (D65) */
    public record Completion(UUID redemptionId, UUID pricedQuoteId, Instant reservedUntil, long finalTotalMinor,
                             String linesJson, String traceJson, String claimedLimitKeysJson, String claimedVisitMonth,
                             Integer claimedVisitSlot, String responseJson) {
    }

    private final JdbcTemplate jdbc;

    public RedemptionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * First statement of a redemption. A concurrent request with the same key blocks here on the
     * unique index until this transaction ends, then finds the key taken (or proceeds if we rolled back).
     *
     * @return true if this request owns the key; false if the key already exists
     */
    public boolean insertInProgress(UUID redemptionId, String idempotencyKey, UUID quoteId) {
        return jdbc.update("""
                INSERT INTO redemption (redemption_id, idempotency_key, quote_id, requested_quote_id, status)
                VALUES (?, ?, ?, ?, 'IN_PROGRESS')
                ON CONFLICT (idempotency_key) DO NOTHING""",
                redemptionId, idempotencyKey, quoteId, quoteId) == 1;
    }

    /** Only committed rows are visible, and a committed redemption always has its response stored. */
    public ExistingRedemption findByKey(String idempotencyKey) {
        return jdbc.queryForObject("SELECT requested_quote_id, response::text FROM redemption WHERE idempotency_key = ?",
                (rs, n) -> new ExistingRedemption(rs.getObject(1, UUID.class), rs.getString(2)), idempotencyKey);
    }

    public void complete(Completion c) {
        jdbc.update("""
                UPDATE redemption
                   SET status = 'PENDING_PAYMENT', quote_id = ?, reserved_until = ?, final_total_minor = ?,
                       lines = ?::jsonb, trace = ?::jsonb, claimed_limit_keys = ?::jsonb,
                       claimed_visit_month = ?, claimed_visit_slot = ?, response = ?::jsonb
                 WHERE redemption_id = ?""",
                c.pricedQuoteId(), Timestamp.from(c.reservedUntil()), c.finalTotalMinor(), c.linesJson(),
                c.traceJson(), c.claimedLimitKeysJson(), c.claimedVisitMonth(), c.claimedVisitSlot(), c.responseJson(),
                c.redemptionId());
    }

    /** Row lock on the redemption so two confirms of one redemption run one after the other. */
    public Optional<LockedRedemption> lockForConfirm(UUID redemptionId) {
        return jdbc.query("""
                SELECT r.status, r.reserved_until > now(), q.customer_id, r.claimed_limit_keys::text,
                       jsonb_array_length(r.claimed_limit_keys), r.claimed_visit_month, r.claimed_visit_slot
                  FROM redemption r JOIN quote q ON q.quote_id = r.quote_id
                 WHERE r.redemption_id = ?
                   FOR UPDATE OF r""",
                (rs, n) -> new LockedRedemption(rs.getString(1), rs.getBoolean(2), rs.getString(3), rs.getString(4),
                        rs.getInt(5), rs.getString(6), rs.getObject(7, Integer.class)),
                redemptionId).stream().findFirst();
    }

    public void markConfirmed(UUID redemptionId) {
        jdbc.update("UPDATE redemption SET status = 'CONFIRMED' WHERE redemption_id = ?", redemptionId);
    }

    /** For reporting only: correctness never depends on it, because claims expire lazily. */
    public int expireOverdue() {
        return jdbc.update("UPDATE redemption SET status = 'EXPIRED' WHERE status = 'PENDING_PAYMENT' AND reserved_until < now()");
    }
}
