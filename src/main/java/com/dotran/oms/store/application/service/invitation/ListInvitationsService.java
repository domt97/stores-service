package com.dotran.oms.store.application.service.invitation;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.dto.invitation.InvitationDto;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.repository.MerchantInvitationRepository;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.service.member.MerchantAccessPolicy;
import com.dotran.oms.store.application.usecase.invitation.ListInvitationsUseCase;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.model.MerchantInvitation;
import com.dotran.oms.store.domain.model.MerchantMember;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The invitations a member may see (U13, U15): every one for the OWNER; for a MANAGER only those it could create now
 * (STAFF, at least one store, every store held); STAFF 403; a non-member 404. Keyset on the invitation id (random
 * order, stable; the UI sorts by {@code createdAt}); the stores of a page in one query. No locks.
 */
@UseCase
@RequiredArgsConstructor
public class ListInvitationsService implements ListInvitationsUseCase {

    private final MerchantMemberRepository members;
    private final MerchantInvitationRepository invitations;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true, timeout = 5)
    public PageDto<InvitationDto> list(MerchantId merchantId, UserId actor, UUID after, int pageSize) {
        MerchantMember member = MerchantAccessPolicy.requireActive(members.findActive(merchantId, actor));
        MerchantAccessPolicy.requireInviterRole(member);
        List<MerchantInvitation> rows = member.getRole() == MemberRole.OWNER
                ? invitations.pageForOwner(merchantId, after, pageSize + 1)
                : invitations.pageForManager(merchantId, member.getId(), after, pageSize + 1);
        boolean more = rows.size() > pageSize;
        List<MerchantInvitation> page = more ? rows.subList(0, pageSize) : rows;
        Map<UUID, Set<StoreId>> stores = invitations.storesOf(merchantId,
                page.stream().map(MerchantInvitation::getId).toList());
        Instant now = clock.instant();
        List<InvitationDto> items = page.stream()
                .map(i -> i.withStores(stores.getOrDefault(i.getId(), Set.of())))
                .map(i -> new InvitationDto(i.getId(), i.getRole().name(),
                        i.sortedStoreIds().stream().map(StoreId::getValue).toList(), i.visibleStatus(now),
                        i.getExpiresAt(), i.getCreatedBy().getValue(), i.getCreatedAt(), i.getAcceptedByUserId()))
                .toList();
        return new PageDto<>(items, more ? page.get(page.size() - 1).getId() : null);
    }
}
