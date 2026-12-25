package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.security.CurrentUser;
import com.dotran.oms.store.application.command.storeconfig.UpdateBusinessHourCmd;
import com.dotran.oms.store.application.command.storeconfig.UpdateStoreConfigCmd;
import com.dotran.oms.store.application.dto.StoreDetailDto;
import com.dotran.oms.store.application.usecase.storeconfig.SettingStoreBusinessHourUseCase;
import com.dotran.oms.store.application.usecase.storeconfig.SettingStoreConfigUseCase;
import com.dotran.oms.store.infrastructure.rest.dto.request.BusinessHourRequest;
import com.dotran.oms.store.infrastructure.rest.dto.request.UpdateStoreConfigRequest;
import com.dotran.oms.store.infrastructure.rest.dto.response.StoreDetailResponse;
import com.dotran.oms.store.infrastructure.rest.mapper.StoreRestMapper;
import com.dotran.oms.store.infrastructure.security.SecurityConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@Tag(name = "Store Configuration", description = "APIs for configuring store settings including business hours and operational configurations")
@WebAdapter
@RestController
@RequestMapping(value = "/v1/store")
@RequiredArgsConstructor
@Slf4j
public class StoreConfigController {

    private final SettingStoreBusinessHourUseCase settingStoreBusinessHourUseCase;
    private final SettingStoreConfigUseCase settingStoreConfigUseCase;
    private final StoreRestMapper storeRestMapper;

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Update business hours", description = "Updates the business hours configuration for a store")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Business hours updated successfully",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreDetailResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "403", description = "STAFF: only the OWNER or a MANAGER of the store", content = @Content),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: the caller's membership is being changed, nothing written; try again (Retry-After)", content = @Content),
            @ApiResponse(responseCode = "400", description = "Invalid request body", content = @Content),
            @ApiResponse(responseCode = "404", description = "Store not found", content = @Content)
    })
    @PutMapping("/merchants/{merchantId}/stores/{storeId}/business-hours")
    public StoreDetailResponse updateBusinessHour(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable UUID storeId,
            @Valid @RequestBody List<BusinessHourRequest> updateBusinessHourRequests) {
        List<UpdateBusinessHourCmd> updateBusinessHourCmds = storeRestMapper
                .fromListRequestToUpdateBusinessHourCmd(updateBusinessHourRequests);
        StoreDetailDto storeDetailDto = settingStoreBusinessHourUseCase.setupBusinessHour(merchantId, storeId, updateBusinessHourCmds,
                actor);
        return storeRestMapper.toStoreDetailResponse(storeDetailDto);
    }

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Update store configuration", description = "Updates the operational configuration settings for a store")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Store configuration updated successfully",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreDetailResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "403", description = "STAFF: only the OWNER or a MANAGER of the store", content = @Content),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: the caller's membership is being changed, nothing written; try again (Retry-After)", content = @Content),
            @ApiResponse(responseCode = "400", description = "Invalid request body", content = @Content),
            @ApiResponse(responseCode = "409", description = "STORE_CURRENCY_FIXED: the currency of a store cannot change; nothing written", content = @Content),
            @ApiResponse(responseCode = "404", description = "Store not found", content = @Content)
    })
    @PutMapping("/merchants/{merchantId}/stores/{storeId}/configs")
    public StoreDetailResponse updateBaseConfig(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable UUID storeId,
            @Valid @RequestBody UpdateStoreConfigRequest updateStoreConfigRequest) {
        UpdateStoreConfigCmd cmd = storeRestMapper.fromUpdateStoreConfigToCmd(updateStoreConfigRequest);
        StoreDetailDto storeDetailDto = settingStoreConfigUseCase.setupStoreConfig(merchantId, storeId, cmd, actor);
        return storeRestMapper.toStoreDetailResponse(storeDetailDto);
    }
}
