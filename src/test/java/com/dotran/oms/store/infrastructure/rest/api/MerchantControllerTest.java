package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.store.application.command.merchant.CreateMerchantCmd;
import com.dotran.oms.store.application.dto.MerchantDto;
import com.dotran.oms.store.application.usecase.merchant.CreateMerchantUseCase;
import com.dotran.oms.store.application.usecase.merchant.GetMerchantUseCase;
import com.dotran.oms.store.infrastructure.rest.dto.request.CreateMerchantRequest;
import com.dotran.oms.store.infrastructure.rest.dto.response.MerchantResponse;
import com.dotran.oms.store.infrastructure.rest.mapper.MerchantRestMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("MerchantController")
class MerchantControllerTest {

    private static final UserId ACTOR = UserId.of("kc-lan");

    @Mock private CreateMerchantUseCase createMerchantUseCase;
    @Mock private GetMerchantUseCase getMerchantUseCase;
    @Mock private MerchantRestMapper merchantRestMapper;

    @InjectMocks
    private MerchantController controller;

    @Test
    @DisplayName("registerMerchant: maps request, calls use case, maps response")
    void registerMerchant_delegates() {
        CreateMerchantRequest request = CreateMerchantRequest.builder().code("M001").name("Tea").build();
        CreateMerchantCmd cmd = mock(CreateMerchantCmd.class);
        MerchantDto dto = mock(MerchantDto.class);
        MerchantResponse response = mock(MerchantResponse.class);
        when(merchantRestMapper.fromRequestToCmd(request)).thenReturn(cmd);
        when(createMerchantUseCase.create(cmd)).thenReturn(dto);
        when(merchantRestMapper.toMerchantResponse(dto)).thenReturn(response);

        assertThat(controller.registerMerchant(ACTOR, request)).isEqualTo(response);
        org.mockito.Mockito.verify(cmd).setRegistrant(ACTOR);
    }

    @Test
    @DisplayName("registerMerchant with a signed-in user: the user goes into the command as the registrant")
    void registerMerchant_passesRegistrant() {
        CreateMerchantRequest request = CreateMerchantRequest.builder().code("M001").name("Tea").build();
        CreateMerchantCmd cmd = CreateMerchantCmd.builder().code("M001").name("Tea").build();
        com.dotran.oms.core.domain.id.UserId user = com.dotran.oms.core.domain.id.UserId.of("kc-lan");
        when(merchantRestMapper.fromRequestToCmd(request)).thenReturn(cmd);
        when(createMerchantUseCase.create(cmd)).thenReturn(mock(MerchantDto.class));

        controller.registerMerchant(user, request);

        assertThat(cmd.getRegistrant()).isEqualTo(user);
    }

    @Test
    @DisplayName("getMerchant: wraps the path id and returns the mapped response")
    void getMerchant_delegates() {
        UUID merchantId = UUID.randomUUID();
        MerchantDto dto = mock(MerchantDto.class);
        MerchantResponse response = mock(MerchantResponse.class);
        when(getMerchantUseCase.getById(MerchantId.of(merchantId), ACTOR)).thenReturn(dto);
        when(merchantRestMapper.toMerchantResponse(dto)).thenReturn(response);

        assertThat(controller.getMerchant(ACTOR, merchantId)).isEqualTo(response);
    }
}
