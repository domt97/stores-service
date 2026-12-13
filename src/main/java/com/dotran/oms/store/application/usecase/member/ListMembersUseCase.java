package com.dotran.oms.store.application.usecase.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.dto.member.MemberDto;
import com.dotran.oms.store.application.dto.member.PageDto;

import java.util.UUID;

public interface ListMembersUseCase {

    /** The ACTIVE members {@code actor} may see (U15): all for the OWNER; itself and the STAFF it may handle for a MANAGER. */
    PageDto<MemberDto> list(MerchantId merchantId, UserId actor, UUID after, int pageSize);
}
