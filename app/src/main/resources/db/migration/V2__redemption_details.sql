-- Redemption details needed by Phase 6 (D45).
--   requested_quote_id: the quote the client asked to redeem. quote_id may later point at a re-priced
--                       quote (D4); this column lets a reused Idempotency-Key be detected.
--   claimed_limit_keys: the limit keys this redemption reserved; confirm must still hold every one.
--   created_at:         when the redemption was made, for audit.
ALTER TABLE redemption ADD COLUMN requested_quote_id UUID        REFERENCES quote (quote_id);
ALTER TABLE redemption ADD COLUMN claimed_limit_keys JSONB       NOT NULL DEFAULT '[]';
ALTER TABLE redemption ADD COLUMN created_at         TIMESTAMPTZ NOT NULL DEFAULT now();
UPDATE redemption SET requested_quote_id = quote_id;
ALTER TABLE redemption ALTER COLUMN requested_quote_id SET NOT NULL;
