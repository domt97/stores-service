-- stores.owner_id held the id of the user who created the store, and nothing reads it (the OWNER is a member, BR-MER-08).
-- With customer accounts a customer's id is the same user id (ADR 0010), so the value would link a store to a customer.
-- This release no longer writes the column; a later one drops it, which also clears what an instance of the previous
-- release writes while this one is rolled out.

-- Fail fast instead of queueing behind running transactions.
SET LOCAL lock_timeout = '5s';

UPDATE stores SET owner_id = NULL WHERE owner_id IS NOT NULL;
