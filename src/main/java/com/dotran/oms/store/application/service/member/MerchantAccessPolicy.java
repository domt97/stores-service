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
 * Who may do what with invitations and members (U1 d/f/g/h/j, U11, U15, T6), in the order the answers are given: the
 * request shape (400, checked before) → not an ACTIVE member 404 "Merchant not found" → a role the action does not list
 * 403 → a member the actor may not see 404 "Member not found" → a store the member does not hold 404 "Store not found".
 * A 404 never says whether the merchant, the member or the store exists.
 */
@UtilityClass
public class MerchantAccessPolicy {

    /** The ACTIVE member, or 404 "Merchant not found" (non-member, REMOVED member, unknown merchant alike). */
    public static MerchantMember requireActive(Optional<MerchantMember> member) {
        return member.filter(MerchantMember::isActive)
                .orElseThrow(() -> new MemberAccessNotFoundException(Constants.ERROR_MSG_MERCHANT_NOT_FOUND));
    }

    /** Invitations and member management are for the OWNER and MANAGERs; STAFF manages nobody (BR-MER-07): 403. */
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
        checkGrant(actor, role, stores);
    }

    /**
     * Whether {@code actor} may give someone {@code role} and {@code stores}, by an invitation or an edit (U1 d/g, U11):
     * the OWNER any MANAGER or STAFF role (stores checked against the merchant by the caller); a MANAGER only STAFF (403)
     * with at least one store (403, U11), every one held by it (404 "Store not found", D-B3); STAFF never (403).
     */
    public static void checkGrant(MerchantMember actor, MemberRole role, Set<StoreId> stores) {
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

    /**
     * The target as locked, when {@code actor} may edit or remove it ({@link MerchantMember#canBeHandledBy}); otherwise
     * 404 "Member not found" — absent, of another merchant, REMOVED, the OWNER, or a member the actor may not see alike
     * (Q1: a MANAGER never learns which id is the OWNER's).
     */
    public static MerchantMember requireHandled(MerchantMember actor, Optional<MerchantMember> target) {
        return target.filter(t -> t.canBeHandledBy(actor)).orElseThrow(MerchantAccessPolicy::memberNotFound);
    }

    public static MemberAccessNotFoundException memberNotFound() {
        return new MemberAccessNotFoundException(Constants.ERROR_MSG_MEMBER_NOT_FOUND);
    }
}
