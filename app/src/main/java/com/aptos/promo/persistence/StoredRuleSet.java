package com.aptos.promo.persistence;

/** A rule_set_version row as read back: its status and JSON content. */
public record StoredRuleSet(long versionId, String status, String content) {

    public boolean isPublished() {
        return "PUBLISHED".equals(status);
    }
}
