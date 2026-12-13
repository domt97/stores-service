package com.dotran.oms.store.domain.enums;

/** PENDING until accepted (single use) or revoked; an expired PENDING invitation is shown as EXPIRED, not stored so. */
public enum InvitationStatus {
    PENDING, ACCEPTED, REVOKED
}
