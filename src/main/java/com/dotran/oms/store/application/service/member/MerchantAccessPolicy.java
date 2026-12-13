package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.store.common.constants.Constants;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.model.MerchantMember;
import lombok.experimental.UtilityClass;

import java.util.Optional;
import java.util.Set;

/**
 * Who may do what with invitations (U1 d/g/j, U11, U15, T6), in the order the answers are given: the request shape
 * (400, checked before) → not an ACTIVE member 404 "Merchant not found" → a role the action does not list 403 → a store
 * the member does not hold 404 "Store not found". A 404 never says whether the merchant exists or the user is a member.
 */
@UtilityClass
public class MerchantAccessPolicy {

    /** The ACTIVE member, or 404 "Merchant not found" (non-member, REMOVED member, unknown merchant alike). */
    public static MerchantMember requireActive(Optional<MerchantMember> member) {
        return member.filter(MerchantMember::isActive)
                .orElseThrow(() -> new MemberAccessNotFoundException(Constants.ERROR_MSG_MERCHANT_NOT_FOUND));
    }

    /** Invitations are for the OWNER and MANAGERs; STAFF manages nobody (BR-MER-07): 403. */
    public static void requireInviterRole(MerchantMember actor) {
        if (actor.getRole() == MemberRole.STAFF) {
            throw new ForbiddenException();
        }
    }

    /**
     * Whether {@code actor} may create an invitation for {@code role} and {@code stores}: the OWNER any MANAGER or STAFF
     * invitation (stores checked against the merchant by the caller); a MANAGER only a STAFF invitation (403) with at
     * least one store (403, U11), every one held by it (404 "Store not found", D-B3); STAFF never (403).
     */
    public static void checkCreate(MerchantMember actor, MemberRole role, Set<StoreId> stores) {
        requireInviterRole(actor);
        if (actor.getRole() == MemberRole.OWNER) {
            return;
        }
        if (role != MemberRole.STAFF || stores.isEmpty()) {
            throw new ForbiddenException();
        }
        if (!actor.holdsAll(stores)) {
            throw new MemberAccessNotFoundException(Constants.ERROR_MSG_STORE_NOT_FOUND);
        }
    }
}
