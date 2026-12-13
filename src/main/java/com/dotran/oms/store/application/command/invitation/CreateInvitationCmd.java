package com.dotran.oms.store.application.command.invitation;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Create an invitation: the raw request values, checked by the use case (400 before any lookup). */
public record CreateInvitationCmd(MerchantId merchantId, String role, List<UUID> storeIds, UserId actor) {

    public CreateInvitationCmd {
        Objects.requireNonNull(merchantId, "merchantId");
        Objects.requireNonNull(actor, "actor");
    }
}
