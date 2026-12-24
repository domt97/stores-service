package com.dotran.oms.store.application.service.merchant;

import com.dotran.oms.store.application.command.merchant.CreateMerchantCmd;
import com.dotran.oms.store.application.dto.MerchantDto;
import com.dotran.oms.store.application.mapper.MerchantDataMapper;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.store.application.event.OutboxEventHelper;
import com.dotran.oms.store.application.repository.MerchantMemberRepository;
import com.dotran.oms.store.application.repository.MerchantRegistrationCounterRepository;
import com.dotran.oms.store.application.repository.MerchantRepository;
import com.dotran.oms.store.application.repository.OutboxEventRepository;
import com.dotran.oms.store.domain.enums.MemberRole;
import com.dotran.oms.store.domain.enums.MemberStatus;
import com.dotran.oms.store.domain.event.OutboxEvent;
import com.dotran.oms.store.domain.model.MerchantMember;
import com.dotran.oms.store.domain.enums.MerchantStatus;
import com.dotran.oms.store.domain.exception.MerchantCodeAlreadyExistsException;
import com.dotran.oms.store.domain.exception.MerchantLimitReachedException;
import com.dotran.oms.store.domain.model.Merchant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("CreateMerchantService")
class CreateMerchantServiceTest {

    @Mock private MerchantRepository merchantRepository;
    @Mock private MerchantDataMapper merchantDataMapper;
    @Mock private MerchantMemberRepository memberRepository;
    @Mock private MerchantRegistrationCounterRepository registrationCounter;
    @Mock private OutboxEventRepository outboxEventRepository;
    @Mock private OutboxEventHelper outboxEventHelper;
    private final java.time.Clock clock = java.time.Clock.fixed(java.time.Instant.parse("2026-12-12T09:00:00Z"),
            java.time.ZoneOffset.UTC);

    private CreateMerchantService createMerchantService;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        createMerchantService = new CreateMerchantService(merchantRepository, merchantDataMapper, memberRepository,
                registrationCounter, outboxEventRepository, outboxEventHelper, clock);
    }

    @Test
    @DisplayName("registers an ACTIVE merchant with a normalized code and returns the saved one")
    void create_registersMerchant() {
        CreateMerchantCmd cmd = CreateMerchantCmd.builder().code(" m001 ").name("Tea Chain")
                .registrant(UserId.of("kc-lan")).build();
        Merchant saved = mock(Merchant.class);
        MerchantDto dto = mock(MerchantDto.class);

        when(merchantRepository.existsByCode("M001")).thenReturn(false);
        when(registrationCounter.countOne(UserId.of("kc-lan"), 5)).thenReturn(true);
        when(merchantRepository.create(any(Merchant.class))).thenReturn(saved);
        when(saved.getId()).thenReturn(com.dotran.oms.core.domain.id.MerchantId.newMerchantId());
        when(merchantDataMapper.toMerchantDto(saved)).thenReturn(dto);

        MerchantDto result = createMerchantService.create(cmd);

        assertThat(result).isEqualTo(dto);
        ArgumentCaptor<Merchant> captor = ArgumentCaptor.forClass(Merchant.class);
        verify(merchantRepository).create(captor.capture());
        assertThat(captor.getValue().getCode()).isEqualTo("M001");
        assertThat(captor.getValue().getStatus()).isEqualTo(MerchantStatus.ACTIVE);
        // the response is built from the persisted merchant, not from the in-memory one
        verify(merchantDataMapper).toMerchantDto(saved);
    }

    @Test
    @DisplayName("a signed-in registrant becomes the OWNER (v0, by themselves) with one MerchantMemberChanged snapshot")
    void create_withRegistrant_createsOwnerAndEvent() {
        UserId lan = UserId.of("kc-lan");
        CreateMerchantCmd cmd = CreateMerchantCmd.builder().code("m001").name("Tea Chain").registrant(lan).build();
        Merchant saved = mock(Merchant.class);
        MerchantId merchantId = MerchantId.newMerchantId();
        OutboxEvent event = mock(OutboxEvent.class);
        when(merchantRepository.existsByCode("M001")).thenReturn(false);
        when(registrationCounter.countOne(UserId.of("kc-lan"), 5)).thenReturn(true);
        when(merchantRepository.create(any(Merchant.class))).thenReturn(saved);
        when(saved.getId()).thenReturn(merchantId);
        when(outboxEventHelper.createMerchantMemberChangedOutboxEvent(any(), org.mockito.ArgumentMatchers.eq(0L)))
                .thenReturn(event);

        createMerchantService.create(cmd);

        ArgumentCaptor<MerchantMember> owner = ArgumentCaptor.forClass(MerchantMember.class);
        verify(memberRepository).insert(owner.capture());
        assertThat(owner.getValue().getMerchantId()).isEqualTo(merchantId);
        assertThat(owner.getValue().getUserId()).isEqualTo(lan);
        assertThat(owner.getValue().getUpdatedBy()).isEqualTo(lan);
        assertThat(owner.getValue().getRole()).isEqualTo(MemberRole.OWNER);
        assertThat(owner.getValue().getStatus()).isEqualTo(MemberStatus.ACTIVE);
        assertThat(owner.getValue().getVersion()).isZero();
        verify(outboxEventHelper).createMerchantMemberChangedOutboxEvent(owner.getValue(), 0L);
        verify(outboxEventRepository).save(event);
    }

    @Test
    @DisplayName("no registrant (a wiring mistake: sign-in is required) → fails, no merchant without an OWNER")
    void create_withoutRegistrant_writesNothing() {
        CreateMerchantCmd cmd = CreateMerchantCmd.builder().code("m001").name("Tea Chain").build();

        assertThatThrownBy(() -> createMerchantService.create(cmd)).isInstanceOf(NullPointerException.class);
        verify(merchantRepository, never()).create(any());
    }

    @Test
    @DisplayName("a registrant id order-service would refuse (unpaired surrogate) → 400, nothing written")
    void create_rejectsRegistrantWithSurrogate() {
        CreateMerchantCmd cmd = CreateMerchantCmd.builder().code("m001").name("Tea Chain")
                .registrant(UserId.of("kc\uD800x")).build();

        assertThatThrownBy(() -> createMerchantService.create(cmd)).isInstanceOf(ValidationException.class)
                .hasMessage("Invalid user id");
        verify(merchantRepository, never()).create(any());
        verify(memberRepository, never()).insert(any());
    }

    @Test
    @DisplayName("duplicate code (any case) → MerchantCodeAlreadyExistsException, nothing saved")
    void create_rejectsDuplicateCode() {
        CreateMerchantCmd cmd = CreateMerchantCmd.builder().code("m001").name("Tea Chain")
                .registrant(UserId.of("kc-lan")).build();
        when(merchantRepository.existsByCode("M001")).thenReturn(true);

        assertThatThrownBy(() -> createMerchantService.create(cmd))
                .isInstanceOf(MerchantCodeAlreadyExistsException.class);
        verify(registrationCounter, never()).countOne(any(), org.mockito.ArgumentMatchers.anyInt());
        verify(merchantRepository, never()).create(any());
    }

    @Test
    @DisplayName("the account has 5 already → MerchantLimitReachedException, nothing saved, no event")
    void create_rejectsBeyondTheLimit() {
        CreateMerchantCmd cmd = CreateMerchantCmd.builder().code("m001").name("Tea Chain")
                .registrant(UserId.of("kc-lan")).build();
        when(merchantRepository.existsByCode("M001")).thenReturn(false);
        when(registrationCounter.countOne(UserId.of("kc-lan"), 5)).thenReturn(false);

        assertThatThrownBy(() -> createMerchantService.create(cmd)).isInstanceOf(MerchantLimitReachedException.class);
        verify(merchantRepository, never()).create(any());
        verify(memberRepository, never()).insert(any());
        verify(outboxEventRepository, never()).save(any());
    }
}
