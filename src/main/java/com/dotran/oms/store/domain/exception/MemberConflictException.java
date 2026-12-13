package com.dotran.oms.store.domain.exception;

import com.dotran.oms.core.exception.BusinessException;

/** A 409 of the invitation flow, with its code ({@code INVITATION_USED}; A2b adds more). Logged at INFO, no stack. */
public class MemberConflictException extends BusinessException {

    public static final String INVITATION_USED = "INVITATION_USED";

    public MemberConflictException(String code, String message) {
        super(message, code);
    }

    public static MemberConflictException invitationUsed() {
        return new MemberConflictException(INVITATION_USED, "The invitation was already accepted");
    }
}
