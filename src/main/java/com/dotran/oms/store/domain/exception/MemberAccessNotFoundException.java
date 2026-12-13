package com.dotran.oms.store.domain.exception;

import com.dotran.oms.core.exception.NotFoundException;

/**
 * A 404 of the member endpoints ("Merchant not found", "Store not found", "Invitation not found"): a non-member, a store
 * the member does not hold or a wrong id. Same body as any 404, but logged at INFO without a stack trace (oms-core logs
 * every NotFoundException at ERROR), so a flood of wrong ids or codes does not fill the error log.
 */
public class MemberAccessNotFoundException extends NotFoundException {

    public MemberAccessNotFoundException(String message) {
        super(message);
    }
}
