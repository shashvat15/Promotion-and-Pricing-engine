-- Nth-visit slot claims (D65). Without them, two orders in flight at once both see N-1 confirmed visits
-- and both get the Nth-visit discount. A redemption that prices an Nth-visit rule claims slot
-- (customer, month, n) with the same conditional-upsert pattern as limit claims.
-- A CONFIRMED slot is permanent: that order was visit n.
CREATE TABLE customer_visit_slot (
    customer_id          TEXT        NOT NULL,
    month                TEXT        NOT NULL CHECK (month ~ '^[0-9]{4}-[0-9]{2}$'),
    n                    INT         NOT NULL CHECK (n >= 1),
    state                TEXT        NOT NULL CHECK (state IN ('RESERVED', 'CONFIRMED')),
    holder_redemption_id UUID        NOT NULL,
    reserved_until       TIMESTAMPTZ,
    PRIMARY KEY (customer_id, month, n)
);

-- Which slot a redemption claimed, so confirm can verify it still holds it.
ALTER TABLE redemption ADD COLUMN claimed_visit_month TEXT;
ALTER TABLE redemption ADD COLUMN claimed_visit_slot  INT;
