package com.aptos.promo.persistence;

import com.aptos.promo.pricing.core.LineResult;
import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.trace.Trace;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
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

    /** A confirmed order: the redemption and the quote it was priced with. */
    public record ConfirmedOrder(UUID redemptionId, StoredQuote pricedQuote) {
    }

    private static final String QUOTE_COLUMNS = """
            q.quote_id, q.version_id, q.engine_version, q.node_budget, q.quoted_at, q.cart::text, q.customer_context::text,
            q.total_minor, q.discount_minor, q.lines::text, q.trace::text, q.result_sha256""";

    public Optional<StoredQuote> find(UUID quoteId) {
        return jdbc.query("SELECT " + QUOTE_COLUMNS + " FROM quote q WHERE q.quote_id = ?",
                (rs, n) -> quote(rs, 0), quoteId).stream().findFirst();
    }

    /**
     * Confirmed orders created in [from, to), oldest first, at most {@code limit}. Each comes with the
     * quote it was actually priced with (a re-priced quote if a claim was lost, D4).
     */
    public List<ConfirmedOrder> confirmedOrders(Instant from, Instant to, int limit) {
        return jdbc.query("SELECT r.redemption_id, " + QUOTE_COLUMNS + """
                  FROM redemption r JOIN quote q ON q.quote_id = r.quote_id
                 WHERE r.status = 'CONFIRMED' AND r.created_at >= ? AND r.created_at < ?
                 ORDER BY r.created_at, r.redemption_id
                 LIMIT ?""",
                (rs, n) -> new ConfirmedOrder(rs.getObject(1, UUID.class), quote(rs, 1)),
                Timestamp.from(from), Timestamp.from(to), limit);
    }

    /** The database clock, so a default simulation window means the same on every replica. */
    public Instant now() {
        return jdbc.queryForObject("SELECT now()", Timestamp.class).toInstant();
    }

    /** Maps the QUOTE_COLUMNS starting after {@code offset} leading columns. */
    private StoredQuote quote(ResultSet rs, int offset) throws SQLException {
        int c = offset;
        return new StoredQuote(rs.getObject(c + 1, UUID.class), rs.getLong(c + 2), rs.getString(c + 3), rs.getLong(c + 4),
                rs.getTimestamp(c + 5).toInstant(), read(rs.getString(c + 6), new TypeReference<Cart>() { }),
                read(rs.getString(c + 7), new TypeReference<StoredContext>() { }), rs.getLong(c + 8), rs.getLong(c + 9),
                read(rs.getString(c + 10), new TypeReference<List<LineResult>>() { }),
                read(rs.getString(c + 11), new TypeReference<Trace>() { }), rs.getString(c + 12));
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
