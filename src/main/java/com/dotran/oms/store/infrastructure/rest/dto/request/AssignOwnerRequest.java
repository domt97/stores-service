package com.dotran.oms.store.infrastructure.rest.dto.request;

/** The user (IdP subject) who becomes the OWNER; checked by the use case (400 without echoing it). */
public record AssignOwnerRequest(String userId) {
}
