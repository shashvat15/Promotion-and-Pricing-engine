package com.aptos.promo.limits;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Confirmed orders per customer per calendar month in Asia/Kolkata, the input to Nth-visit rules. */
@Repository
public class VisitCounter {

    private final JdbcTemplate jdbc;

    public VisitCounter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** One atomic statement: concurrent confirms for one customer cannot lose a count. */
    public void recordConfirmedOrder(String customerId) {
        jdbc.update("""
                INSERT INTO customer_visit (customer_id, month, confirmed_orders)
                VALUES (?, to_char(now() AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM'), 1)
                ON CONFLICT (customer_id, month) DO UPDATE
                   SET confirmed_orders = customer_visit.confirmed_orders + 1""", customerId);
    }

    /**
     * Counts this order as visit n of {@code month}, but only if exactly n-1 are confirmed so far. If
     * another order was confirmed first, this order is no longer visit n, so its Nth-visit price is
     * stale (D65).
     *
     * @return false if this order can no longer be visit n
     */
    public boolean recordNthVisit(String customerId, java.time.YearMonth month, int n) {
        if (n == 1) {
            return jdbc.update("INSERT INTO customer_visit (customer_id, month, confirmed_orders) VALUES (?, ?, 1) "
                    + "ON CONFLICT (customer_id, month) DO NOTHING", customerId, month.toString()) == 1;
        }
        return jdbc.update("UPDATE customer_visit SET confirmed_orders = confirmed_orders + 1 "
                + "WHERE customer_id = ? AND month = ? AND confirmed_orders = ?", customerId, month.toString(), n - 1) == 1;
    }
}
