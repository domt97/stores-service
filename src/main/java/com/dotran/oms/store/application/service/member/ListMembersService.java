package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.dto.member.MemberDto;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.usecase.member.ListMembersUseCase;
import com.dotran.oms.store.domain.model.MerchantMember;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * The ACTIVE members a member may see (U15, Q6; {@link MerchantMember#isListedFor}): all for the OWNER; itself and the
 * STAFF it may handle for a MANAGER; STAFF 403; a non-member 404. Keyset on the member id; each row and its stores in
 * one statement. No locks.
 */
@UseCase
@RequiredArgsConstructor
public class ListMembersService implements ListMembersUseCase {

    private final MerchantMemberRepository members;

    @Override
    @Transactional(readOnly = true, timeout = 5)
    public PageDto<MemberDto> list(MerchantId merchantId, UserId actorUser, UUID after, int pageSize) {
        MerchantMember actor = MerchantAccessPolicy.requireActive(members.findActive(merchantId, actorUser));
        MerchantAccessPolicy.requireInviterRole(actor);
        List<MerchantMember> rows = members.pageMembers(actor, after, pageSize + 1);
        boolean more = rows.size() > pageSize;
        List<MerchantMember> page = more ? rows.subList(0, pageSize) : rows;
        return new PageDto<>(page.stream().map(EditMemberService::dto).toList(),
                more ? page.get(page.size() - 1).getId().getValue() : null);
    }
}
