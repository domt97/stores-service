package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.security.CurrentUser;
import com.dotran.oms.store.application.command.store.AddStoreAvailabilityCmd;
import com.dotran.oms.store.application.command.store.CancelStoreAvailabilityCmd;
import com.dotran.oms.store.application.command.store.CloseStoreCmd;
import com.dotran.oms.store.application.command.store.CreateStoreCmd;
import com.dotran.oms.store.application.command.store.GetStoreCmd;
import com.dotran.oms.store.application.command.store.ReopenStoreCmd;
import com.dotran.oms.store.application.dto.StoreAvailabilityDto;
import com.dotran.oms.store.application.dto.StoreDetailDto;
import com.dotran.oms.store.application.usecase.store.AddStoreAvailabilityUseCase;
import com.dotran.oms.store.application.usecase.store.CancelStoreAvailabilityUseCase;
import com.dotran.oms.store.application.usecase.store.CloseStoreUseCase;
import com.dotran.oms.store.application.usecase.store.CreateStoreUseCase;
import com.dotran.oms.store.application.usecase.store.GetStoreUseCase;
import com.dotran.oms.store.application.usecase.store.ReopenStoreUseCase;
import com.dotran.oms.store.common.id.StoreAvailabilityId;
import com.dotran.oms.store.infrastructure.rest.dto.request.AddStoreAvailabilityRequest;
import com.dotran.oms.store.infrastructure.rest.dto.request.CreateStoreRequest;
import com.dotran.oms.store.infrastructure.rest.dto.response.StoreAvailabilityResponse;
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
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Tag(name = "Store Management", description = "APIs for managing store lifecycle, availability and operations")
@WebAdapter
@RestController
@RequestMapping(value = "/v1/store")
@RequiredArgsConstructor
@Slf4j
public class StoreController {

    private final StoreRestMapper storeRestMapper;
    private final CreateStoreUseCase createStoreUseCase;
    private final GetStoreUseCase getStoreUseCase;
    private final CloseStoreUseCase closeStoreUseCase;
    private final ReopenStoreUseCase reopenStoreUseCase;
    private final AddStoreAvailabilityUseCase addStoreAvailabilityUseCase;
    private final CancelStoreAvailabilityUseCase cancelStoreAvailabilityUseCase;

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Create a new store", description = "Creates a new store. Its code (A-Z, 0-9 and _, at most 20; small letters become capitals) and its currency (ISO 4217) cannot change later")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "201", description = "Store created successfully",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreDetailResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "403", description = "Only the OWNER creates stores", content = @Content),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: the caller's membership is being changed, nothing written; try again (Retry-After)", content = @Content),
            @ApiResponse(responseCode = "400", description = "Invalid request body", content = @Content),
            @ApiResponse(responseCode = "404", description = "Merchant not found", content = @Content),
            @ApiResponse(responseCode = "409", description = "STORE_CODE_TAKEN: another store of the merchant has this code", content = @Content)
    })
    @PostMapping("/merchants/{merchantId}/stores")
    @ResponseStatus(HttpStatus.CREATED)
    public StoreDetailResponse createStore(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @RequestBody @Valid CreateStoreRequest createStoreRequest) {
        CreateStoreCmd createStoreCmd = storeRestMapper.fromRequestToCmd(createStoreRequest);
        createStoreCmd.setMerchantId(MerchantId.of(merchantId));
        createStoreCmd.setActor(actor);
        StoreDetailDto storeDetailDto = createStoreUseCase.create(createStoreCmd);
        return storeRestMapper.toStoreDetailResponse(storeDetailDto);
    }

    @Operation(summary = "Get store details", description = "Retrieves detailed information about a specific store. Open without a token (storefront). ownerId is always null")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Store found",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreDetailResponse.class))),
            @ApiResponse(responseCode = "404", description = "Store not found", content = @Content)
    })
    @GetMapping("/merchants/{merchantId}/stores/{storeId}")
    @ResponseStatus(HttpStatus.OK)
    public StoreDetailResponse getStore(
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable("storeId") UUID id) {
        log.info("StoreController - getStore: START");
        StoreDetailDto storeDetailDto = getStoreUseCase.getStoreByMerchantIdAndStoreId(
                GetStoreCmd.builder()
                        .merchantId(MerchantId.of(merchantId))
                        .storeId(StoreId.of(id))
                        .build());
        log.info("StoreController - getStore: END");
        return storeRestMapper.toStoreDetailResponse(storeDetailDto);
    }

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Close a store", description = "Closes an active store, preventing new orders")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Store closed successfully",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreDetailResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "403", description = "STAFF: only the OWNER or a MANAGER of the store", content = @Content),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: the caller's membership is being changed, nothing written; try again (Retry-After)", content = @Content),
            @ApiResponse(responseCode = "404", description = "Store not found", content = @Content),
            @ApiResponse(responseCode = "409", description = "Store is already closed", content = @Content)
    })
    @PutMapping("/merchants/{merchantId}/stores/{storeId}/close")
    @ResponseStatus(HttpStatus.OK)
    public StoreDetailResponse closeStore(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable("storeId") UUID id) {
        CloseStoreCmd cmd = storeRestMapper.fromRequestToCloseStoreCmd(merchantId, id);
        cmd.setActor(actor);
        StoreDetailDto storeDetailDto = closeStoreUseCase.close(cmd);
        return storeRestMapper.toStoreDetailResponse(storeDetailDto);
    }

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Reopen a store", description = "Reopens a closed store, allowing new orders")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Store reopened successfully",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreDetailResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "403", description = "STAFF: only the OWNER or a MANAGER of the store", content = @Content),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: the caller's membership is being changed, nothing written; try again (Retry-After)", content = @Content),
            @ApiResponse(responseCode = "404", description = "Store not found", content = @Content),
            @ApiResponse(responseCode = "409", description = "Store is already open", content = @Content)
    })
    @PutMapping("/merchants/{merchantId}/stores/{storeId}/reopen")
    @ResponseStatus(HttpStatus.OK)
    public StoreDetailResponse reopenStore(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable("storeId") UUID id) {
        StoreDetailDto storeDetailDto = reopenStoreUseCase.reopen(
                ReopenStoreCmd.builder()
                        .merchantId(MerchantId.of(merchantId))
                        .storeId(StoreId.of(id))
                        .actor(actor)
                        .build()
        );
        return storeRestMapper.toStoreDetailResponse(storeDetailDto);
    }

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Add store availability", description = "Adds a new availability schedule for the store")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "201", description = "Availability added successfully",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreAvailabilityResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "403", description = "STAFF: only the OWNER or a MANAGER of the store", content = @Content),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: the caller's membership is being changed, nothing written; try again (Retry-After)", content = @Content),
            @ApiResponse(responseCode = "400", description = "Invalid request body", content = @Content),
            @ApiResponse(responseCode = "404", description = "Merchant not found, or store not found for this merchant", content = @Content)
    })
    @PostMapping("/merchants/{merchantId}/stores/{storeId}/availability")
    @ResponseStatus(HttpStatus.CREATED)
    public StoreAvailabilityResponse addStoreAvailability(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable("storeId") UUID id,
            @RequestBody @Valid AddStoreAvailabilityRequest request) {
        log.info("StoreController - addStoreAvailability: START for storeId={}", id);

        AddStoreAvailabilityCmd cmd = storeRestMapper.fromRequestToAddStoreAvailabilityCmd(request);
        cmd.setMerchantId(MerchantId.of(merchantId));
        cmd.setStoreId(StoreId.of(id));
        cmd.setActor(actor);

        StoreAvailabilityDto storeAvailabilityDto = addStoreAvailabilityUseCase.add(cmd);

        log.info("StoreController - addStoreAvailability: END");
        return storeRestMapper.toStoreAvailabilityResponse(storeAvailabilityDto);
    }

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Cancel store availability", description = "Cancels an existing availability schedule")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "204", description = "Availability cancelled successfully", content = @Content),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "403", description = "STAFF: only the OWNER or a MANAGER of the store", content = @Content),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: the caller's membership is being changed, nothing written; try again (Retry-After)", content = @Content),
            @ApiResponse(responseCode = "404", description = "Merchant not found, store not found for this merchant, or availability not found", content = @Content),
            @ApiResponse(responseCode = "422", description = "Availability already cancelled", content = @Content)
    })
    @PostMapping("/merchants/{merchantId}/stores/{storeId}/availability/{storeAvailabilityId}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelStoreAvailability(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable("storeId") UUID id,
            @Parameter(description = "Store Availability ID", required = true) @PathVariable UUID storeAvailabilityId) {
        log.info("StoreController - cancelStoreAvailability: START for storeId={}", id);
        cancelStoreAvailabilityUseCase.cancel(CancelStoreAvailabilityCmd.builder()
                .merchantId(MerchantId.of(merchantId))
                .storeId(StoreId.of(id))
                .storeAvailabilityId(StoreAvailabilityId.of(storeAvailabilityId))
                .actor(actor)
                .build());
        log.info("StoreController - cancelStoreAvailability: END");
    }
}
