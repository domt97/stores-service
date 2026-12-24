-- How many merchants each account has registered (BR-MER-11, at most 5, for the life of the account). Keyed by the account,
-- not by a merchant: a registration takes a place in its own transaction, a transfer (BR-MER-08) never touches it.

-- Fail fast instead of queueing behind running transactions.
SET LOCAL lock_timeout = '5s';

CREATE TABLE merchant_registration_counters
(
    -- The IdP subject (BR-USR-07): never an email, name or phone.
    user_id    VARCHAR(255) PRIMARY KEY,
    -- No upper bound here: an account may have registered more than 5 before the limit; it only cannot add one.
    registered INT          NOT NULL,
    CONSTRAINT ck_merchant_registration_counters_registered CHECK (registered > 0),
    CONSTRAINT ck_merchant_registration_counters_user CHECK (char_length(user_id) BETWEEN 1 AND 255)
);

-- Existing merchants count for the user of their first member row, if that row was created together with the merchant: a
-- registration writes both in one transaction, and nothing changes either created_at later (a transfer, a rejoin or a
-- republish does not). A first OWNER the platform admin assigned later registered nothing.
-- merchants.created_at is a TIMESTAMP that Hibernate writes in UTC, whatever the time zone of the JVM or the session.
INSERT INTO merchant_registration_counters (user_id, registered)
SELECT f.user_id, count(*)
FROM merchants m
         JOIN (SELECT DISTINCT ON (merchant_id) merchant_id, user_id, created_at
               FROM merchant_members
               ORDER BY merchant_id, created_at, id) f ON f.merchant_id = m.id
WHERE f.created_at BETWEEN (m.created_at AT TIME ZONE 'UTC') - INTERVAL '1 minute'
          AND (m.created_at AT TIME ZONE 'UTC') + INTERVAL '1 minute'
GROUP BY f.user_id;
