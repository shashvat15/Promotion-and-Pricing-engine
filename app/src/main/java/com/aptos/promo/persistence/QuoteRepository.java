package com.aptos.promo.persistence;

import com.aptos.promo.pricing.core.LineResult;
import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.trace.Trace;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class QuoteRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public QuoteRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void insert(StoredQuote q) {
        jdbc.update("""
                INSERT INTO quote (quote_id, version_id, engine_version, node_budget, customer_id, branch_id, quoted_at, cart,
                                   customer_context, total_minor, discount_minor, lines, trace, result_sha256)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?::jsonb, ?::jsonb, ?)""",
                q.quoteId(), q.versionId(), q.engineVersion(), q.nodeBudget(), q.cart().customerId(), q.cart().branchId(),
                Timestamp.from(q.quotedAt()), write(q.cart()), write(q.context()), q.totalMinor(), q.discountMinor(),
                write(q.lines()), write(q.trace()), q.resultSha256());
    }

    public Optional<StoredQuote> find(UUID quoteId) {
        return jdbc.query("""
                SELECT quote_id, version_id, engine_version, node_budget, quoted_at, cart::text, customer_context::text,
                       total_minor, discount_minor, lines::text, trace::text, result_sha256
                  FROM quote WHERE quote_id = ?""",
                (rs, n) -> new StoredQuote(rs.getObject(1, UUID.class), rs.getLong(2), rs.getString(3), rs.getLong(4),
                        rs.getTimestamp(5).toInstant(), read(rs.getString(6), new TypeReference<Cart>() { }),
                        read(rs.getString(7), new TypeReference<StoredContext>() { }), rs.getLong(8), rs.getLong(9),
                        read(rs.getString(10), new TypeReference<List<LineResult>>() { }),
                        read(rs.getString(11), new TypeReference<Trace>() { }), rs.getString(12)),
                quoteId).stream().findFirst();
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialise " + value.getClass().getSimpleName(), e);
        }
    }

    private <T> T read(String text, TypeReference<T> type) {
        try {
            return json.readValue(text, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("stored JSON no longer reads as " + type.getType(), e);
        }
    }
}
