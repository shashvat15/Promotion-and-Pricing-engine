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
}
