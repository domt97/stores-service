-- BR-STO-01: a store code is 1-20 of A-Z, 0-9 and "_"; it becomes part of every order number (ADR 0011 part B).
-- Codes in small letters are put in capitals. A code that does not fit, or two that become the same one, stop the
-- migration: they are corrected by hand first, with the merchant.
SET LOCAL lock_timeout = '5s';

-- First of all: UPDATE and then ALTER would raise the lock and could deadlock with a running instance's write.
LOCK TABLE stores IN ACCESS EXCLUSIVE MODE;

DO $$
DECLARE
    bad text;
BEGIN
    SELECT string_agg(id::text, ', ') INTO bad
    FROM (SELECT id FROM stores WHERE code !~ '^[A-Za-z0-9_]{1,20}$' ORDER BY id LIMIT 20) s;
    IF bad IS NOT NULL THEN
        RAISE EXCEPTION 'V18: store codes outside [A-Z0-9_]{1,20}, correct them first (first 20 store ids): %', bad;
    END IF;

    SELECT string_agg(ids, '; ') INTO bad
    FROM (SELECT string_agg(id::text, ', ' ORDER BY id) AS ids
          FROM stores
          GROUP BY merchant_id, upper(code COLLATE "C")
          HAVING count(*) > 1
          ORDER BY 1 LIMIT 20) s;
    IF bad IS NOT NULL THEN
        RAISE EXCEPTION 'V18: store codes of one merchant that differ only in case, correct them first (store ids): %', bad;
    END IF;
END $$;

UPDATE stores SET code = upper(code COLLATE "C") WHERE code <> upper(code COLLATE "C");

ALTER TABLE stores ADD CONSTRAINT ck_stores_code CHECK (code ~ '^[A-Z0-9_]{1,20}$');

-- BR-STO-09: the store's currency as the SKUs hold it, in capitals: order-service and cart-service compare the two
-- exactly. Any other value stays as it is; such a store cannot be priced until it is corrected by hand.
UPDATE store_configs SET currency = upper(currency COLLATE "C")
WHERE currency ~ '^[A-Za-z]{3}$' AND currency <> upper(currency COLLATE "C");
