package com.dotran.oms.store.domain.exception;

import com.dotran.oms.core.exception.BusinessException;

/** A 409 of the member and invitation flows, with its code. Logged at INFO, no stack. */
public class MemberConflictException extends BusinessException {

    public static final String INVITATION_USED = "INVITATION_USED";
    public static final String INVITATION_INVALID = "INVITATION_INVALID";
    public static final String ALREADY_MEMBER = "ALREADY_MEMBER";
    public static final String MEMBER_CHANGED = "MEMBER_CHANGED";

    public MemberConflictException(String code, String message) {
        super(message, code);
    }

    public static MemberConflictException invitationUsed() {
        return new MemberConflictException(INVITATION_USED, "The invitation was already accepted");
    }

    /** U12: the creator could not create this invitation now; it stays PENDING (the OWNER may revoke it). */
    public static MemberConflictException invitationInvalid() {
        return new MemberConflictException(INVITATION_INVALID, "The invitation is no longer valid");
    }

    public static MemberConflictException alreadyMember() {
        return new MemberConflictException(ALREADY_MEMBER, "Already a member of this merchant");
    }

    /** D-A6: the edit carried a version that is no longer the member's; reload it. Never says the current version. */
    public static MemberConflictException memberChanged() {
        return new MemberConflictException(MEMBER_CHANGED, "The member changed, reload it");
    }
}
