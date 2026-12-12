package com.dotran.oms.store.application.service.member;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.repository.MerchantMemberRepository.Membership;
import com.dotran.oms.store.application.repository.MerchantMemberRepository.StoreSummary;
import com.dotran.oms.store.common.constants.Constants;
import com.dotran.oms.store.domain.model.MerchantMember;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("ListMyMembershipsService and ListMemberStoresService")
class MemberListServicesTest {

    private static final UserId LAN = UserId.of("kc-lan");
    private static final MerchantId M = MerchantId.of(UUID.randomUUID());

    @Mock private MerchantMemberRepository members;

    private static List<Membership> memberships(int n) {
        return IntStream.range(0, n).mapToObj(i -> new Membership(UUID.randomUUID(), UUID.randomUUID(), "m" + i, "OWNER"))
                .toList();
    }

    @Test
    @DisplayName("my memberships: asks one more than the page; nextAfter = last merchant id only when there is more")
    void myMemberships() {
        ListMyMembershipsService service = new ListMyMembershipsService(members);
        List<Membership> three = memberships(3);
        when(members.pageForUser(LAN, null, 3)).thenReturn(three);

        PageDto<Membership> page = service.list(LAN, null, 2);
        assertThat(page.items()).containsExactlyElementsOf(three.subList(0, 2));
        assertThat(page.nextAfter()).isEqualTo(three.get(1).merchantId());

        when(members.pageForUser(LAN, null, 6)).thenReturn(three);
        assertThat(service.list(LAN, null, 5).nextAfter()).isNull();
    }

    @Test
    @DisplayName("stores: a non-member gets the same 404 as an unknown merchant and no store is read")
    void storesNonMember() {
        ListMemberStoresService service = new ListMemberStoresService(members);
        when(members.findActive(M, LAN)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.list(M, LAN, null, 20)).isInstanceOf(NotFoundException.class)
                .hasMessage(Constants.ERROR_MSG_MERCHANT_NOT_FOUND);
        verify(members, never()).pageStores(any(), any(), anyInt());
    }

    @Test
    @DisplayName("stores: the member's page, nextAfter = last store id when there is more")
    void storesMember() {
        ListMemberStoresService service = new ListMemberStoresService(members);
        MerchantMember owner = MerchantMember.newOwner(M, LAN, LAN, Instant.now());
        List<StoreSummary> rows = IntStream.range(0, 3)
                .mapToObj(i -> new StoreSummary(UUID.randomUUID(), "Q" + i, "Q" + i, "ACTIVE")).toList();
        when(members.findActive(M, LAN)).thenReturn(Optional.of(owner));
        when(members.pageStores(owner, null, 3)).thenReturn(rows);

        PageDto<StoreSummary> page = service.list(M, LAN, null, 2);
        assertThat(page.items()).hasSize(2);
        assertThat(page.nextAfter()).isEqualTo(rows.get(1).storeId());
    }
}
