package com.dotran.oms.store.application.command.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;

import java.util.Objects;
import java.util.UUID;

/** Republish member snapshots after {@code after} (null = from the start), optionally of one merchant. */
public record RepublishMembersCmd(MerchantId merchantId, UUID after, UserId admin) {

    public RepublishMembersCmd {
        Objects.requireNonNull(admin, "admin");
    }
}
