-- Every read of a store loads its business hours: without this index each one scans the whole table (7 rows per store).
-- The cart's read loads up to 10 stores per call (ADR 0011).
-- A plain CREATE INDEX takes SHARE on store_business_hours (writes wait, reads go on); the table is small.
SET LOCAL lock_timeout = '5s';

CREATE INDEX idx_store_business_hours_store ON store_business_hours (store_id);
