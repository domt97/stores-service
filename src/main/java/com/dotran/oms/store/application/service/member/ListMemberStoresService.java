package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.repository.MerchantMemberRepository.StoreSummary;
import com.dotran.oms.store.application.usecase.member.ListMemberStoresUseCase;
import com.dotran.oms.store.common.constants.Constants;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.model.MerchantMember;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * The stores of a merchant that the signed-in member holds: all of them for the OWNER, its own for a MANAGER or STAFF.
 * A user who is not an ACTIVE member gets the same 404 as for an unknown merchant (membership is not revealed). Ignores
 * the merchant's status (Q35).
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class ListMemberStoresService implements ListMemberStoresUseCase {

    private final MerchantMemberRepository members;

    @Override
    @Transactional(readOnly = true, timeout = 5)
    public PageDto<StoreSummary> list(MerchantId merchantId, UserId user, UUID after, int pageSize) {
        MerchantMember member = members.findActive(merchantId, user).orElseThrow(() -> {
            // The user id is in the MDC (oms-core); never in the message.
            log.info("Access denied as 404: merchantId={}", merchantId.getValue());
            return new MemberAccessNotFoundException(Constants.ERROR_MSG_MERCHANT_NOT_FOUND);
        });
        List<StoreSummary> rows = members.pageStores(member, after, pageSize + 1);
        boolean more = rows.size() > pageSize;
        List<StoreSummary> page = more ? rows.subList(0, pageSize) : rows;
        return new PageDto<>(List.copyOf(page), more ? page.get(page.size() - 1).storeId() : null);
    }
}
