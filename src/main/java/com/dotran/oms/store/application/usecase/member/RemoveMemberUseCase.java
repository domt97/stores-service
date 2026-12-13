package com.dotran.oms.store.application.usecase.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.dto.member.RemovedMemberDto;
import com.dotran.oms.store.common.id.MerchantMemberId;

public interface RemoveMemberUseCase {

    /** ACTIVE → REMOVED with no stores (one snapshot); the OWNER removing a REMOVED member: nothing written. */
    RemovedMemberDto remove(MerchantId merchantId, MerchantMemberId memberId, UserId actor);
}
