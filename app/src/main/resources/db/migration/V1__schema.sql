-- Schema from docs/DESIGN.md "Data model". Postgres is the only datastore.

-- Immutable rule sets. A row is inserted as DRAFT; publishing flips it to PUBLISHED once.
CREATE SEQUENCE rule_set_version_seq START 1;

CREATE TABLE rule_set_version (
    version_id     BIGINT      PRIMARY KEY,
    content        JSONB       NOT NULL,
    content_sha256 CHAR(64)    NOT NULL,
    status         TEXT        NOT NULL CHECK (status IN ('DRAFT', 'PUBLISHED')),
    created_by     TEXT        NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- A published version is never changed or deleted: replay of old quotes depends on it.
CREATE FUNCTION forbid_published_change() RETURNS trigger AS $$
BEGIN
    IF OLD.status = 'PUBLISHED' THEN
        RAISE EXCEPTION 'rule_set_version % is published and immutable', OLD.version_id;
    END IF;
    RETURN CASE WHEN TG_OP = 'DELETE' THEN OLD ELSE NEW END;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER rule_set_version_immutable
    BEFORE UPDATE OR DELETE ON rule_set_version
    FOR EACH ROW EXECUTE FUNCTION forbid_published_change();

-- The one pointer publishing moves. Exactly one row (id = 1).
-- The version in force for a request is decided by the database clock (D43):
--   CASE WHEN effective_at <= now() THEN version_id ELSE previous_version_id END
-- so every replica switches at the same instant, with no dependence on replica clocks or NOTIFY.
CREATE TABLE active_rule_set (
    id                  INT         PRIMARY KEY CHECK (id = 1),
    version_id          BIGINT      NOT NULL REFERENCES rule_set_version (version_id),
    previous_version_id BIGINT      NOT NULL REFERENCES rule_set_version (version_id),
    effective_at        TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Version 0: an empty published rule set, so a fresh system is ready and prices at gross.
INSERT INTO rule_set_version (version_id, content, content_sha256, status, created_by)
VALUES (0, '{"rules": []}', encode(sha256('{"rules": []}'::bytea), 'hex'), 'PUBLISHED', 'system');
INSERT INTO active_rule_set (id, version_id, previous_version_id, effective_at) VALUES (1, 0, 0, now());

-- Every quote, with everything needed to replay and audit it.
CREATE TABLE quote (
    quote_id         UUID        PRIMARY KEY,
    version_id       BIGINT      NOT NULL REFERENCES rule_set_version (version_id),
    engine_version   TEXT        NOT NULL,
    customer_id      TEXT        NOT NULL,
    branch_id        TEXT        NOT NULL,
    quoted_at        TIMESTAMPTZ NOT NULL,
    cart             JSONB       NOT NULL,
    customer_context JSONB       NOT NULL,
    total_minor      BIGINT      NOT NULL,
    discount_minor   BIGINT      NOT NULL,
    lines            JSONB       NOT NULL,
    trace            JSONB       NOT NULL,
    result_sha256    CHAR(64)    NOT NULL
);
CREATE INDEX quote_customer_time ON quote (customer_id, quoted_at);

-- The state-changing side; stores the response for idempotent replays.
CREATE TABLE redemption (
    redemption_id     UUID        PRIMARY KEY,
    idempotency_key   TEXT        NOT NULL UNIQUE,
    quote_id          UUID        NOT NULL REFERENCES quote (quote_id),
    status            TEXT        NOT NULL CHECK (status IN ('IN_PROGRESS', 'PENDING_PAYMENT', 'CONFIRMED', 'EXPIRED')),
    reserved_until    TIMESTAMPTZ,
    final_total_minor BIGINT,
    lines             JSONB,
    trace             JSONB,
    response          JSONB
);
CREATE INDEX redemption_status_expiry ON redemption (status, reserved_until);

-- One row per customer and offer: every once-per-30-days decision is made on this row.
CREATE TABLE customer_offer_limit (
    customer_id          TEXT        NOT NULL,
    limit_key            TEXT        NOT NULL,
    state                TEXT        NOT NULL CHECK (state IN ('RESERVED', 'CONFIRMED')),
    holder_redemption_id UUID,
    reserved_until       TIMESTAMPTZ,
    last_redeemed_at     TIMESTAMPTZ,
    PRIMARY KEY (customer_id, limit_key)
);

-- Confirmed orders per customer per calendar month (Asia/Kolkata), input to Nth-visit rules.
CREATE TABLE customer_visit (
    customer_id      TEXT NOT NULL,
    month            TEXT NOT NULL CHECK (month ~ '^[0-9]{4}-[0-9]{2}$'),
    confirmed_orders INT  NOT NULL DEFAULT 0,
    PRIMARY KEY (customer_id, month)
);
