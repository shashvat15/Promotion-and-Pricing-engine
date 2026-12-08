package com.aptos.promo.persistence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class RuleSetRepository {

    private final JdbcTemplate jdbc;

    public RuleSetRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Stores a draft and returns its new version id. */
    public long insertDraft(String content, String contentSha256, String createdBy) {
        Long id = jdbc.queryForObject("""
                INSERT INTO rule_set_version (version_id, content, content_sha256, status, created_by)
                VALUES (nextval('rule_set_version_seq'), ?::jsonb, ?, 'DRAFT', ?)
                RETURNING version_id""", Long.class, content, contentSha256, createdBy);
        return id;
    }

    public Optional<StoredRuleSet> find(long versionId) {
        return jdbc.query("SELECT version_id, status, content::text FROM rule_set_version WHERE version_id = ?",
                (rs, n) -> new StoredRuleSet(rs.getLong(1), rs.getString(2), rs.getString(3)), versionId)
                .stream().findFirst();
    }

    /** @return false if the version was not a draft (already published, or a concurrent publish won) */
    public boolean markPublished(long versionId) {
        return jdbc.update("UPDATE rule_set_version SET status = 'PUBLISHED' WHERE version_id = ? AND status = 'DRAFT'",
                versionId) == 1;
    }

    /**
     * Moves the pointer. The new version takes effect 2 s later on the database clock; until then
     * requests get whichever version is in force right now. That is the old previous_version_id if an
     * earlier publish has not taken effect yet, so a version replaced within 2 s is never served.
     * The right-hand sides read the row as it was before this UPDATE.
     */
    public ActivePointer movePointer(long versionId) {
        return jdbc.queryForObject("""
                UPDATE active_rule_set
                   SET previous_version_id = CASE WHEN effective_at <= now() THEN version_id ELSE previous_version_id END,
                       version_id = ?, effective_at = now() + interval '2 seconds', updated_at = now()
                 WHERE id = 1
                RETURNING version_id, previous_version_id, effective_at""",
                (rs, n) -> new ActivePointer(rs.getLong(1), rs.getLong(2), rs.getTimestamp(3).toInstant()), versionId);
    }

    /** Delivered to listeners only when the surrounding transaction commits. */
    public void notifyPublished(long versionId) {
        jdbc.queryForObject("SELECT pg_notify('rules_published', ?)", Object.class, Long.toString(versionId));
    }

    public ActivePointer readPointer() {
        return jdbc.queryForObject("SELECT version_id, previous_version_id, effective_at FROM active_rule_set WHERE id = 1",
                (rs, n) -> new ActivePointer(rs.getLong(1), rs.getLong(2), rs.getTimestamp(3).toInstant()));
    }
}
