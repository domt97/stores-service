package com.dotran.oms.store.application.usecase.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.repository.MerchantMemberRepository.StoreSummary;

import java.util.UUID;

public interface ListMemberStoresUseCase {

    /** The stores of merchant {@code m} the signed-in member holds (all for the OWNER); 404 for a non-member. */
    PageDto<StoreSummary> list(MerchantId merchantId, UserId user, UUID after, int pageSize);
}
