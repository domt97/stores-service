package com.dotran.oms.store.application.command.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;

import java.util.Objects;

/**
 * Assign or transfer a merchant's OWNER (BR-MER-08, U10), by the platform admin. {@code userId} is the raw value from the
 * request, checked by the use case ({@code MemberUserIds}); {@code admin} is the signed-in admin's subject.
 */
public record AssignOwnerCmd(MerchantId merchantId, String userId, UserId admin) {

    public AssignOwnerCmd {
        Objects.requireNonNull(merchantId, "merchantId");
        Objects.requireNonNull(admin, "admin");
    }
}
