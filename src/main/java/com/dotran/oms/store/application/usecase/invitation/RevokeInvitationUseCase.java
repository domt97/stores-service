package com.dotran.oms.store.application.usecase.invitation;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;

import java.util.UUID;

public interface RevokeInvitationUseCase {

    /** PENDING → REVOKED (idempotent); returns the status after the call. ACCEPTED → 409 INVITATION_USED. */
    String revoke(MerchantId merchantId, UUID invitationId, UserId actor);
}
