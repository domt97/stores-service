-- Merchant invitations (ADR 0008, BR-MER-07/10, U3, U13): a member's bearer code that lets a user join the merchant as
-- MANAGER or STAFF (never OWNER, U1 j), valid 7 days, single use, revocable. Only the SHA-256 of the code is stored.
-- Rows are kept (history, no purge). Accept arrives in stores A2b.

-- The foreign keys take SHARE ROW EXCLUSIVE on merchants, merchant_members and stores while this runs: fail fast.
SET LOCAL lock_timeout = '5s';

CREATE TABLE merchant_invitations
(
    id                   UUID         PRIMARY KEY,
    merchant_id          UUID         NOT NULL,
    role                 VARCHAR(20)  NOT NULL,
    code_hash            BYTEA        NOT NULL,     -- SHA-256 of the code; the code itself is never stored
    status               VARCHAR(20)  NOT NULL,
    expires_at           TIMESTAMPTZ  NOT NULL,
    created_by_member_id UUID         NOT NULL,
    accepted_by_user_id  VARCHAR(255),
    revoked_by_member_id UUID,                      -- the member who revoked it (NULL unless REVOKED)
    created_at           TIMESTAMPTZ  NOT NULL,
    updated_at           TIMESTAMPTZ  NOT NULL,
    CONSTRAINT fk_merchant_invitations_merchant FOREIGN KEY (merchant_id) REFERENCES merchants (id),
    CONSTRAINT fk_merchant_invitations_creator FOREIGN KEY (created_by_member_id, merchant_id)
        REFERENCES merchant_members (id, merchant_id),
    CONSTRAINT fk_merchant_invitations_revoker FOREIGN KEY (revoked_by_member_id, merchant_id)
        REFERENCES merchant_members (id, merchant_id),
    CONSTRAINT uk_merchant_invitations_code_hash UNIQUE (code_hash),
    CONSTRAINT uk_merchant_invitations_id_merchant UNIQUE (id, merchant_id),
    CONSTRAINT ck_merchant_invitations_role CHECK (role IN ('MANAGER', 'STAFF')),
    CONSTRAINT ck_merchant_invitations_status CHECK (status IN ('PENDING', 'ACCEPTED', 'REVOKED')),
    CONSTRAINT ck_merchant_invitations_code_hash CHECK (octet_length(code_hash) = 32),
    CONSTRAINT ck_merchant_invitations_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_merchant_invitations_accepted CHECK ((status = 'ACCEPTED') = (accepted_by_user_id IS NOT NULL)),
    CONSTRAINT ck_merchant_invitations_accepter
        CHECK (accepted_by_user_id IS NULL OR char_length(accepted_by_user_id) BETWEEN 1 AND 255),
    CONSTRAINT ck_merchant_invitations_revoked CHECK ((status = 'REVOKED') = (revoked_by_member_id IS NOT NULL))
);
CREATE INDEX idx_merchant_invitations_merchant ON merchant_invitations (merchant_id, id);

CREATE TABLE merchant_invitation_stores
(
    invitation_id UUID NOT NULL,
    store_id      UUID NOT NULL,
    merchant_id   UUID NOT NULL,
    CONSTRAINT pk_merchant_invitation_stores PRIMARY KEY (invitation_id, store_id),
    CONSTRAINT fk_merchant_invitation_stores_invitation FOREIGN KEY (invitation_id, merchant_id)
        REFERENCES merchant_invitations (id, merchant_id),
    CONSTRAINT fk_merchant_invitation_stores_store FOREIGN KEY (store_id, merchant_id)
        REFERENCES stores (id, merchant_id)
);
CREATE INDEX idx_merchant_invitation_stores_store ON merchant_invitation_stores (store_id);
