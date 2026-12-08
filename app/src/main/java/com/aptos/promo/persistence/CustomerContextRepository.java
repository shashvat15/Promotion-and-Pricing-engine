package com.aptos.promo.persistence;

import com.aptos.promo.pricing.model.CustomerContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.time.Instant;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.TreeSet;

@Repository
public class CustomerContextRepository {

    /**
     * Everything a new quote needs from the database, read in one round trip at one instant.
     *
     * @param now            the database's now(): used as quoted_at and as the quoteTime the core prices with,
     *                       so version choice, audit timestamp and time-based rules share one clock
     * @param ruleSetVersion the version in force at {@code now} (D43); identical on every replica
     */
    public record QuoteInputs(Instant now, long ruleSetVersion, CustomerContext customer) {
    }

    private final JdbcTemplate jdbc;

    public CustomerContextRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * now() is fixed for the whole statement, so every part below sees the same instant. All lookups
     * are by primary key (or its prefix). A limit key counts as used while it is confirmed within the
     * last 30 days or reserved by a live redemption: exactly the opposite of the claim upsert's
     * "can be claimed" condition.
     */
    public QuoteInputs read(String customerId) {
        return jdbc.queryForObject("""
                WITH t AS (SELECT now() AS at, to_char(now() AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM') AS month)
                SELECT t.at,
                       t.month,
                       (SELECT CASE WHEN effective_at <= t.at THEN version_id ELSE previous_version_id END
                          FROM active_rule_set WHERE id = 1),
                       (SELECT confirmed_orders FROM customer_visit v WHERE v.customer_id = ? AND v.month = t.month),
                       ARRAY(SELECT limit_key FROM customer_offer_limit
                              WHERE customer_id = ?
                                AND ((state = 'CONFIRMED' AND last_redeemed_at >= t.at - make_interval(days => window_days))
                                  OR (state = 'RESERVED'  AND reserved_until  >= t.at))
                              ORDER BY limit_key),
                       -- Nth-visit slots another live redemption holds this month (D65); a confirmed slot
                       -- needs no listing, because its visit is already in confirmed_orders.
                       ARRAY(SELECT n FROM customer_visit_slot s
                              WHERE s.customer_id = ? AND s.month = t.month
                                AND s.state = 'RESERVED' AND s.reserved_until >= t.at
                              ORDER BY n)
                  FROM t""",
                (rs, n) -> {
                    Array keys = rs.getArray(5);
                    Array slots = rs.getArray(6);
                    CustomerContext customer = new CustomerContext(YearMonth.parse(rs.getString(2)), rs.getInt(4),
                            new TreeSet<>(Arrays.asList((String[]) keys.getArray())),
                            new TreeSet<>(Arrays.asList((Integer[]) slots.getArray())));
                    return new QuoteInputs(rs.getTimestamp(1).toInstant(), rs.getLong(3), customer);
                },
                customerId, customerId, customerId);
    }
}
