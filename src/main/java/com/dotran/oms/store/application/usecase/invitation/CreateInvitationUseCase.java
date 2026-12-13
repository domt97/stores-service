package com.dotran.oms.store.application.usecase.invitation;

import com.dotran.oms.store.application.command.invitation.CreateInvitationCmd;
import com.dotran.oms.store.application.dto.invitation.CreatedInvitationDto;

public interface CreateInvitationUseCase {

    /** A PENDING invitation for 7 days; the code is returned once and only its hash is stored. */
    CreatedInvitationDto create(CreateInvitationCmd cmd);
}
