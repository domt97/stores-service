package com.dotran.oms.store.domain.exception;

/**
 * A member write could not get its row locks in time (lock timeout, deadlock, statement cancel or transaction timeout):
 * 503 {@code MEMBER_BUSY} with {@code Retry-After: 1}, nothing written. Raised by the member services, and by
 * {@code SellerAccessGuard} when a seller write cannot lock the acting member's row.
 */
public class MemberBusyException extends RuntimeException {

    public static final String CODE = "MEMBER_BUSY";
    public static final int RETRY_AFTER_SECONDS = 1;

    public MemberBusyException(Throwable cause) {
        super("Membership is being changed, try again", cause);
    }
}
