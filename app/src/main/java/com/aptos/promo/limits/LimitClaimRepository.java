package com.aptos.promo.limits;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

/**
 * Once-per-30-days claims. Every decision for one customer and offer is made on one row, by one
 * statement, on the database clock, so two branches redeeming in the same second serialise on the
 * row lock and exactly one wins.
 */
@Repository
public class LimitClaimRepository {

    private final JdbcTemplate jdbc;

    public LimitClaimRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The design's conditional upsert, except the RELEASED branch (D7) and the window: the redeemed
     * rule's own window ({@code EXCLUDED.window_days}) replaces the fixed 30 days (D64). Postgres locks a
     * conflicting row and re-evaluates the WHERE on its latest committed version, so concurrent claims
     * on any replica queue up and exactly one finds the row claimable.
     *
     * @return true if this redemption now holds the claim; false if it is held or used (claim lost)
     */
    public boolean claim(String customerId, String limitKey, int windowDays, UUID redemptionId) {
        return !jdbc.queryForList("""
                INSERT INTO customer_offer_limit (customer_id, limit_key, state, holder_redemption_id, reserved_until, window_days)
                VALUES (?, ?, 'RESERVED', ?, now() + interval '10 minutes', ?)
                ON CONFLICT (customer_id, limit_key) DO UPDATE
                   SET state = 'RESERVED',
                       holder_redemption_id = EXCLUDED.holder_redemption_id,
                       reserved_until = EXCLUDED.reserved_until,
                       window_days = EXCLUDED.window_days
                 WHERE (customer_offer_limit.state = 'RESERVED'  AND customer_offer_limit.reserved_until < now())
                    OR (customer_offer_limit.state = 'CONFIRMED'
                        AND customer_offer_limit.last_redeemed_at < now() - make_interval(days => EXCLUDED.window_days))
                RETURNING holder_redemption_id""", UUID.class, customerId, limitKey, redemptionId, windowDays).isEmpty();
    }

    /**
     * Confirms this redemption's claims, but only those it still holds unexpired. A reservation that
     * expired and was taken by someone else is not touched.
     *
     * @return how many claims were confirmed; the caller compares it with how many it made
     */
    public int confirm(String customerId, String claimedKeysJson, UUID redemptionId) {
        return jdbc.update("""
                UPDATE customer_offer_limit
                   SET state = 'CONFIRMED', last_redeemed_at = now(), reserved_until = NULL
                 WHERE customer_id = ?
                   AND limit_key IN (SELECT jsonb_array_elements_text(?::jsonb))
                   AND holder_redemption_id = ?
                   AND state = 'RESERVED'
                   AND reserved_until > now()""", customerId, claimedKeysJson, redemptionId);
    }
}
