package com.aptos.promo.limits;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.YearMonth;
import java.util.UUID;

/**
 * Nth-visit slot claims (D65): one row per (customer, month, n), decided by one statement on the
 * database clock, exactly like limit claims. Concurrent orders that both price as visit n queue on
 * the row lock, and one wins.
 */
@Repository
public class VisitSlotRepository {

    private final JdbcTemplate jdbc;

    public VisitSlotRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** @return true if this redemption now holds slot n; false if another holds it or has confirmed it */
    public boolean claim(String customerId, YearMonth month, int n, UUID redemptionId) {
        return !jdbc.queryForList("""
                INSERT INTO customer_visit_slot (customer_id, month, n, state, holder_redemption_id, reserved_until)
                VALUES (?, ?, ?, 'RESERVED', ?, now() + interval '10 minutes')
                ON CONFLICT (customer_id, month, n) DO UPDATE
                   SET holder_redemption_id = EXCLUDED.holder_redemption_id,
                       reserved_until = EXCLUDED.reserved_until
                 WHERE customer_visit_slot.state = 'RESERVED' AND customer_visit_slot.reserved_until < now()
                RETURNING holder_redemption_id""", UUID.class, customerId, month.toString(), n, redemptionId).isEmpty();
    }

    /** @return 1 if this redemption still held slot n unexpired and it is now CONFIRMED, else 0 */
    public int confirm(String customerId, YearMonth month, int n, UUID redemptionId) {
        return jdbc.update("""
                UPDATE customer_visit_slot SET state = 'CONFIRMED', reserved_until = NULL
                 WHERE customer_id = ? AND month = ? AND n = ? AND holder_redemption_id = ?
                   AND state = 'RESERVED' AND reserved_until > now()""",
                customerId, month.toString(), n, redemptionId);
    }
}
