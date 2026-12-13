package com.dotran.oms.store.application.command.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.common.id.MerchantMemberId;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Edit a MANAGER or STAFF member: the raw request values ({@code role}, {@code storeIds}, the {@code version} the client
 * saw), checked by the use case (400 before any lookup).
 */
public record EditMemberCmd(MerchantId merchantId, MerchantMemberId memberId, String role, List<UUID> storeIds,
                            Long version, UserId actor) {

    public EditMemberCmd {
        Objects.requireNonNull(merchantId, "merchantId");
        Objects.requireNonNull(memberId, "memberId");
        Objects.requireNonNull(actor, "actor");
    }
}
