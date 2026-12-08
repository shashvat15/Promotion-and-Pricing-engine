package com.aptos.promo.checker;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Invariants checked over every stored row with set-based SQL: nothing is sampled. Each query
 * returns (rows checked, rows violating).
 */
final class DatabaseChecks {

    private final Connection db;

    DatabaseChecks(Connection db) {
        this.db = db;
    }

    List<Result> run() throws SQLException {
        return List.of(
                count("1. Line discounts sum exactly to the quote's total discount", """
                        SELECT count(*), count(*) FILTER (WHERE q.discount_minor <> (
                                SELECT coalesce(sum((l->>'itemDiscountMinor')::bigint + (l->>'orderDiscountShareMinor')::bigint), 0)
                                  FROM jsonb_array_elements(q.lines) l))
                          FROM quote q"""),
                count("2. Total = gross - discount and no line is negative", """
                        SELECT count(*), count(*) FILTER (WHERE
                                   q.total_minor < 0
                                OR q.total_minor + q.discount_minor <> (SELECT sum((l->>'grossMinor')::bigint) FROM jsonb_array_elements(q.lines) l)
                                OR EXISTS (SELECT 1 FROM jsonb_array_elements(q.lines) l
                                            WHERE (l->>'netMinor')::bigint < 0
                                               OR (l->>'netMinor')::bigint <> (l->>'grossMinor')::bigint
                                                    - (l->>'itemDiscountMinor')::bigint - (l->>'orderDiscountShareMinor')::bigint))
                          FROM quote q"""),
                count("3. At most one confirmed use of a limited offer per customer per window", """
                        WITH used AS (
                            SELECT q.customer_id, rule->>'limitKey' AS limit_key, r.redemption_id, r.created_at,
                                   (rule->'limit'->>'days')::int AS window_days
                              FROM redemption r
                              JOIN quote q ON q.quote_id = r.quote_id
                              JOIN rule_set_version v ON v.version_id = q.version_id
                              CROSS JOIN jsonb_array_elements(r.trace->'applied') a
                              CROSS JOIN jsonb_array_elements(v.content->'rules') rule
                             WHERE r.status = 'CONFIRMED' AND rule->>'id' = a->>'rule' AND rule->>'limitKey' IS NOT NULL)
                        SELECT (SELECT count(*) FROM used),
                               (SELECT count(*) FROM used u1 JOIN used u2
                                    ON u1.customer_id = u2.customer_id AND u1.limit_key = u2.limit_key
                                   AND u1.redemption_id < u2.redemption_id
                                   AND abs(extract(epoch FROM u1.created_at - u2.created_at))
                                       < greatest(u1.window_days, u2.window_days) * 86400)"""),
                count("3b. At most one confirmed order per customer per month is the Nth visit", """
                        WITH nth AS (
                            SELECT q.customer_id, to_char(q.quoted_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM') AS month,
                                   (c->>'n')::int AS n, r.redemption_id
                              FROM redemption r
                              JOIN quote q ON q.quote_id = r.quote_id
                              JOIN rule_set_version v ON v.version_id = q.version_id
                              CROSS JOIN jsonb_array_elements(r.trace->'applied') a
                              CROSS JOIN jsonb_array_elements(v.content->'rules') rule
                              CROSS JOIN jsonb_array_elements(coalesce(rule->'conditions', '[]'::jsonb)) c
                             WHERE r.status = 'CONFIRMED' AND rule->>'id' = a->>'rule'
                               AND c->>'type' = 'NTH_VISIT_IN_MONTH')
                        SELECT (SELECT count(DISTINCT redemption_id) FROM nth),
                               (SELECT count(*) FROM (SELECT 1 FROM nth GROUP BY customer_id, month, n
                                                       HAVING count(DISTINCT redemption_id) > 1) dup)"""),
                count("4. Every rule in a quote's trace belongs to its recorded version", """
                        SELECT count(*), count(*) FILTER (WHERE (q.trace->>'version')::bigint <> q.version_id OR EXISTS (
                                   SELECT 1 FROM jsonb_array_elements(q.trace->'applied' || q.trace->'rejected') t
                                    WHERE NOT EXISTS (SELECT 1 FROM jsonb_array_elements(v.content->'rules') r
                                                       WHERE r->>'id' = t->>'rule')))
                          FROM quote q JOIN rule_set_version v ON v.version_id = q.version_id"""),
                // Atomic publish across replicas: each version is in force for one unbroken stretch of database
                // time, so the quotes of two versions can never interleave. A replica that decided the version
                // from its own (skewed) clock would keep quoting the old version after the switch.
                count("4b. Versions never interleave in time across replicas (atomic publish)", """
                        WITH span AS (SELECT version_id, min(quoted_at) AS lo, max(quoted_at) AS hi
                                        FROM quote GROUP BY version_id)
                        SELECT (SELECT count(*) FROM span),
                               (SELECT count(*) FROM span a JOIN span b
                                    ON a.version_id < b.version_id AND a.lo < b.hi AND b.lo < a.hi)"""),
                count("Claims: every CONFIRMED redemption still holds its claims", """
                        SELECT count(*), count(*) FILTER (WHERE EXISTS (
                                   SELECT 1 FROM jsonb_array_elements_text(r.claimed_limit_keys) k
                                    WHERE NOT EXISTS (SELECT 1 FROM customer_offer_limit c JOIN quote q ON q.quote_id = r.quote_id
                                                       WHERE c.customer_id = q.customer_id AND c.limit_key = k
                                                         AND c.state = 'CONFIRMED' AND c.holder_redemption_id = r.redemption_id)))
                          FROM redemption r WHERE r.status = 'CONFIRMED'"""),
                count("Claims: every CONFIRMED claim is held by a CONFIRMED redemption", """
                        SELECT count(*), count(*) FILTER (WHERE NOT EXISTS (
                                   SELECT 1 FROM redemption r WHERE r.redemption_id = c.holder_redemption_id AND r.status = 'CONFIRMED'))
                          FROM customer_offer_limit c WHERE c.state = 'CONFIRMED'"""));
    }

    private Result count(String invariant, String sql) throws SQLException {
        try (Statement s = db.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return new Result(invariant, rs.getLong(1), rs.getLong(2), "");
        }
    }
}
