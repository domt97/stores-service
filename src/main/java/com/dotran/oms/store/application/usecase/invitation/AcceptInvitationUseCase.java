package com.dotran.oms.store.application.usecase.invitation;

import com.dotran.oms.store.application.command.invitation.AcceptInvitationCmd;
import com.dotran.oms.store.application.dto.invitation.AcceptedInvitationDto;

public interface AcceptInvitationUseCase {

    /**
     * Joins the invitation's merchant as its MANAGER or STAFF member (U1 c, U12, U13). 404 for an unknown, revoked or
     * expired code; 409 INVITATION_USED, INVITATION_INVALID or ALREADY_MEMBER; a failed accept writes nothing.
     */
    AcceptedInvitationDto accept(AcceptInvitationCmd cmd);
}
