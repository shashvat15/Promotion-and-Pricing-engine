-- The search node budget is part of a quote's pricing basis (D57): a truncated answer depends on it,
-- so replay must use the budget the quote was priced with, not today's setting.
-- Every quote before this migration was priced with the original budget of 50,000.
ALTER TABLE quote ADD COLUMN node_budget BIGINT NOT NULL DEFAULT 50000;
ALTER TABLE quote ALTER COLUMN node_budget DROP DEFAULT;
