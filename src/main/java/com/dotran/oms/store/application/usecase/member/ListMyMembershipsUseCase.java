package com.dotran.oms.store.application.usecase.member;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.repository.MerchantMemberRepository.Membership;

import java.util.UUID;

public interface ListMyMembershipsUseCase {

    /** The signed-in user's ACTIVE memberships, by merchant id. */
    PageDto<Membership> list(UserId user, UUID after, int pageSize);
}
