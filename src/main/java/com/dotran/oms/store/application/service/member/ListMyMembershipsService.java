package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.repository.MerchantMemberRepository.Membership;
import com.dotran.oms.store.application.usecase.member.ListMyMembershipsUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/** The signed-in user's own ACTIVE memberships (scoped by the user only), keyset on merchant id. */
@UseCase
@RequiredArgsConstructor
public class ListMyMembershipsService implements ListMyMembershipsUseCase {

    private final MerchantMemberRepository members;

    @Override
    @Transactional(readOnly = true, timeout = 5)
    public PageDto<Membership> list(UserId user, UUID after, int pageSize) {
        List<Membership> rows = members.pageForUser(user, after, pageSize + 1);
        boolean more = rows.size() > pageSize;
        List<Membership> page = more ? rows.subList(0, pageSize) : rows;
        return new PageDto<>(List.copyOf(page), more ? page.get(page.size() - 1).merchantId() : null);
    }
}
