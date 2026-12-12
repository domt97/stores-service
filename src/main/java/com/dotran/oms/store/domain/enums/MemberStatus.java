package com.dotran.oms.store.domain.enums;

/** ACTIVE members act for the merchant; a REMOVED member has no access at all and keeps its row for a rejoin. */
public enum MemberStatus {
    ACTIVE, REMOVED
}
