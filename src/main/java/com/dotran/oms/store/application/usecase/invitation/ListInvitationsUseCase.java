package com.dotran.oms.store.application.usecase.invitation;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.dto.invitation.InvitationDto;
import com.dotran.oms.store.application.dto.member.PageDto;

import java.util.UUID;

public interface ListInvitationsUseCase {

    /** The OWNER sees every invitation, a MANAGER those it could create now (U15); STAFF 403; a non-member 404. */
    PageDto<InvitationDto> list(MerchantId merchantId, UserId actor, UUID after, int pageSize);
}
