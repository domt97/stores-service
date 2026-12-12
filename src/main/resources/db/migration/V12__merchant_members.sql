-- Merchant members (ADR 0008, BR-MER-07..10): who may act for which merchant and stores. Every write of a member row
-- puts its snapshot in the outbox in the same transaction (event MerchantMemberChanged). Rows are never deleted: a
-- removed member keeps its row (status REMOVED), its version and its id, which a rejoin reuses.

-- Fail fast instead of queueing behind running transactions and blocking every query on stores.
SET LOCAL lock_timeout = '5s';

-- Target of the composite foreign key below (same pattern as uk_store_products_id_store, V3).
ALTER TABLE stores ADD CONSTRAINT uk_stores_id_merchant UNIQUE (id, merchant_id);
-- The store's ownerId becomes optional (expand step; the entity and the request change in stores PR B).
ALTER TABLE stores ALTER COLUMN owner_id DROP NOT NULL;

CREATE TABLE merchant_members
(
    id                 UUID         PRIMARY KEY,
    merchant_id        UUID         NOT NULL,
    -- The IdP subject (BR-USR-07): never an email, name or phone.
    user_id            VARCHAR(255) NOT NULL,
    role               VARCHAR(20)  NOT NULL,
    status             VARCHAR(20)  NOT NULL,
    -- 0 when created, + 1 on every write (guarded update): the version of the published snapshot.
    version            BIGINT       NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL,
    updated_at         TIMESTAMPTZ  NOT NULL,
    -- Who made the last content change (the member, its registrant, or the admin); a republish leaves it. Never in
    -- the event.
    updated_by_user_id VARCHAR(255) NOT NULL,
    CONSTRAINT fk_merchant_members_merchant FOREIGN KEY (merchant_id) REFERENCES merchants (id),
    -- One membership per (merchant, user), kept forever: a rejoin reuses the row and its id.
    CONSTRAINT uk_merchant_members_merchant_user UNIQUE (merchant_id, user_id),
    CONSTRAINT uk_merchant_members_id_merchant UNIQUE (id, merchant_id),
    CONSTRAINT ck_merchant_members_role CHECK (role IN ('OWNER', 'MANAGER', 'STAFF')),
    CONSTRAINT ck_merchant_members_status CHECK (status IN ('ACTIVE', 'REMOVED')),
    CONSTRAINT ck_merchant_members_version CHECK (version >= 0),
    CONSTRAINT ck_merchant_members_user CHECK (char_length(user_id) BETWEEN 1 AND 255)
);
-- My memberships (keyset on merchant_id).
CREATE INDEX idx_merchant_members_user_merchant ON merchant_members (user_id, merchant_id);
-- At most one ACTIVE OWNER per merchant (BR-MER-08); the merchant row lock serialises the writers, this is the backstop.
-- A partial index cannot be deferred: a transfer removes the old OWNER before it promotes the new one.
CREATE UNIQUE INDEX uk_merchant_members_one_owner ON merchant_members (merchant_id)
    WHERE role = 'OWNER' AND status = 'ACTIVE';

-- The stores an ACTIVE MANAGER or STAFF member holds (BR-MER-10, at most 100). The current set only: the rows of a
-- removed or promoted member are deleted.
CREATE TABLE merchant_member_stores
(
    member_id   UUID NOT NULL,
    store_id    UUID NOT NULL,
    merchant_id UUID NOT NULL,
    CONSTRAINT pk_merchant_member_stores PRIMARY KEY (member_id, store_id),
    CONSTRAINT fk_merchant_member_stores_member FOREIGN KEY (member_id, merchant_id)
        REFERENCES merchant_members (id, merchant_id),
    CONSTRAINT fk_merchant_member_stores_store FOREIGN KEY (store_id, merchant_id) REFERENCES stores (id, merchant_id)
);
CREATE INDEX idx_merchant_member_stores_store ON merchant_member_stores (store_id);
