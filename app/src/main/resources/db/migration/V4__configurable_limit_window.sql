-- Limit windows are configurable per rule (D64). A claim row remembers the window it was claimed under,
-- so the quote-time context read knows how long a confirmed use blocks the offer.
-- Every claim before this migration was made under the fixed 30-day window.
ALTER TABLE customer_offer_limit ADD COLUMN window_days INT NOT NULL DEFAULT 30 CHECK (window_days BETWEEN 1 AND 365);
ALTER TABLE customer_offer_limit ALTER COLUMN window_days DROP DEFAULT;
