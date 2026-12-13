-- The member list (stores A3, U15) walks one merchant's members by id: without this index the planner may walk the
-- primary key or (id, merchant_id) in id order and filter by merchant, reading every merchant's rows.
-- A plain CREATE INDEX takes SHARE on merchant_members (writes wait, reads go on); the table is small (~25k rows).
SET LOCAL lock_timeout = '5s';

CREATE INDEX idx_merchant_members_merchant ON merchant_members (merchant_id, id);
