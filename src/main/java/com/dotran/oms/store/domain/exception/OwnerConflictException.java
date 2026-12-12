package com.dotran.oms.store.domain.exception;

/**
 * An OWNER assignment or transfer lost to a concurrent membership write (for example the target user's row appeared
 * meanwhile): 409 {@code OWNER_CONFLICT}, nothing written. The admin calls again.
 */
public class OwnerConflictException extends RuntimeException {

    public static final String CODE = "OWNER_CONFLICT";

    public OwnerConflictException() {
        super("The membership changed meanwhile, try again");
    }
}
