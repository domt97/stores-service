package com.dotran.oms.store.infrastructure.rest.dto.request;

/**
 * The invitation code, in the body only (never a path or query, which are logged). Its shape is checked by the use
 * case, never by Bean Validation (Spring logs a failed {@code @Valid} with the value at DEBUG). {@code toString} never
 * prints the code (Spring MVC logs the request object at DEBUG).
 */
public record AcceptInvitationRequest(String code) {

    @Override
    public String toString() {
        return "AcceptInvitationRequest[code=[redacted]]";
    }
}
