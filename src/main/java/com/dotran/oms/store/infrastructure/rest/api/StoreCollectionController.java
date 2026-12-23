package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.domain.page.DomainPageRequest;
import com.dotran.oms.core.domain.page.PagedResult;
import com.dotran.oms.core.security.CurrentUser;
import com.dotran.oms.store.application.command.collection.AddProductCollectionCmd;
import com.dotran.oms.store.application.command.collection.CreateStoreCollectionCmd;
import com.dotran.oms.store.application.command.collection.GetCollectionDetailCmd;
import com.dotran.oms.store.application.command.collection.GetCollectionProductsCmd;
import com.dotran.oms.store.application.command.collection.GetListCollectionCmd;
import com.dotran.oms.store.application.command.collection.RemoveProductCollectionCmd;
import com.dotran.oms.store.application.dto.StoreCollectionDto;
import com.dotran.oms.store.application.usecase.collection.AddProductCollectionUseCase;
import com.dotran.oms.store.application.usecase.collection.CreateStoreCollectionUseCase;
import com.dotran.oms.store.application.usecase.collection.GetCollectionProductsUseCase;
import com.dotran.oms.store.application.usecase.collection.GetListStoreCollectionUseCase;
import com.dotran.oms.store.application.usecase.collection.GetStoreCollectionUseCase;
import com.dotran.oms.store.application.usecase.collection.RemoveProductFromCollectionUseCase;
import com.dotran.oms.store.common.id.StoreCollectionId;
import com.dotran.oms.store.infrastructure.rest.dto.request.UpsertStoreCollectionRequest;
import com.dotran.oms.store.infrastructure.rest.dto.response.StoreCollectionResponse;
import com.dotran.oms.store.infrastructure.rest.dto.response.StoreProductPreviewResponse;
import com.dotran.oms.store.infrastructure.rest.mapper.StoreCollectionRestMapper;
import com.dotran.oms.store.infrastructure.rest.mapper.StoreProductRestMapper;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@Tag(name = "Store Collection Management", description = "APIs for managing product collections within a store")
@WebAdapter
@RestController
@RequestMapping(value = "/v1/store")
@RequiredArgsConstructor
@Slf4j
public class StoreCollectionController {

    private final CreateStoreCollectionUseCase createStoreCollectionUseCase;
    private final GetStoreCollectionUseCase getStoreCollectionUseCase;
    private final GetListStoreCollectionUseCase getListStoreCollectionUseCase;
    private final AddProductCollectionUseCase addProductCollectionUseCase;
    private final RemoveProductFromCollectionUseCase removeProductCollectionUseCase;
    private final GetCollectionProductsUseCase getCollectionProductsUseCase;
    private final StoreCollectionRestMapper restMapper;
    private final StoreProductRestMapper storeProductRestMapper;

    static final int MAX_PAGE_SIZE = 100;

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Create a collection", description = "Creates a new product collection in the specified store")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "201", description = "Collection created successfully",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreCollectionResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "403", description = "STAFF: only the OWNER or a MANAGER of the store", content = @Content),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: the caller's membership is being changed, nothing written; try again (Retry-After)", content = @Content),
            @ApiResponse(responseCode = "400", description = "Invalid request body", content = @Content),
            @ApiResponse(responseCode = "404", description = "Store not found, or a product is not in this store", content = @Content)
    })
    @PostMapping("/merchants/{merchantId}/stores/{storeId}/collections")
    @ResponseStatus(HttpStatus.CREATED)
    public StoreCollectionResponse create(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable UUID storeId,
            @RequestBody @Valid UpsertStoreCollectionRequest request) {
        CreateStoreCollectionCmd cmd = restMapper.fromRequestToCreateCmd(request);
        cmd.setMerchantId(MerchantId.of(merchantId));
        cmd.setStoreId(StoreId.of(storeId));
        cmd.setActor(actor);

        StoreCollectionDto storeCollectionDto = createStoreCollectionUseCase.create(cmd);

        return restMapper.fromDtoToResponse(storeCollectionDto);
    }

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Get all collections", description = "Retrieves all collection belong to the store")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Collections retrieved successfully",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreCollectionResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "404", description = "Store not found", content = @Content)
    })
    @GetMapping("/merchants/{merchantId}/stores/{storeId}/collections")
    @ResponseStatus(HttpStatus.OK)
    public List<StoreCollectionResponse> getAll(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable UUID storeId) {
        GetListCollectionCmd cmd = GetListCollectionCmd.builder()
                .merchantId(MerchantId.of(merchantId))
                .storeId(StoreId.of(storeId))
                .actor(actor)
                .build();

        List<StoreCollectionDto> storeCollectionDtos = getListStoreCollectionUseCase.getListCollectionByStoreId(cmd);

        return storeCollectionDtos
                .stream()
                .map(restMapper::fromDtoToResponse)
                .toList();
    }

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Get collection details", description = "Retrieves detailed information about a specific product collection")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Collection found",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreCollectionResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "404", description = "Store or collection not found", content = @Content)
    })
    @GetMapping("/merchants/{merchantId}/stores/{storeId}/collections/{collectionId}")
    @ResponseStatus(HttpStatus.OK)
    public StoreCollectionResponse getDetails(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable UUID storeId,
            @Parameter(description = "Collection ID", required = true) @PathVariable UUID collectionId) {
        GetCollectionDetailCmd cmd = GetCollectionDetailCmd.builder()
                .merchantId(MerchantId.of(merchantId))
                .storeId(StoreId.of(storeId))
                .actor(actor)
                .storeCollectionId(StoreCollectionId.of(collectionId))
                .build();

        StoreCollectionDto storeCollectionDto = getStoreCollectionUseCase.getCollectionById(cmd);

        return restMapper.fromDtoToResponse(storeCollectionDto);
    }

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "List the products in a collection", description = "Products of the collection, paged and ordered by name then id")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Products retrieved",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = PagedResult.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "400", description = "Invalid page number or size (1-" + MAX_PAGE_SIZE + ")", content = @Content),
            @ApiResponse(responseCode = "404", description = "Store or collection not found", content = @Content)
    })
    @GetMapping("/merchants/{merchantId}/stores/{storeId}/collections/{collectionId}/products")
    @ResponseStatus(HttpStatus.OK)
    public PagedResult<StoreProductPreviewResponse> getProducts(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable UUID storeId,
            @Parameter(description = "Collection ID", required = true) @PathVariable UUID collectionId,
            @Parameter(description = "Page number", example = "0") @RequestParam(defaultValue = "0") Integer pageNumber,
            @Parameter(description = "Page size", example = "20") @RequestParam(defaultValue = "20") Integer pageSize) {
        RestPaging.check(pageNumber, pageSize, MAX_PAGE_SIZE);
        GetCollectionProductsCmd cmd = GetCollectionProductsCmd.builder()
                .merchantId(MerchantId.of(merchantId))
                .storeId(StoreId.of(storeId))
                .actor(actor)
                .storeCollectionId(StoreCollectionId.of(collectionId))
                .build();
        DomainPageRequest pageRequest = DomainPageRequest.builder()
                .pageNumber(pageNumber)
                .pageSize(pageSize)
                .build();

        return getCollectionProductsUseCase.getProducts(cmd, pageRequest)
                .map(storeProductRestMapper::toStoreProductPreviewResponse);
    }

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Add products to collection", description = "Adds one or more products to an existing collection. "
            + "Idempotent (BR-CAT-15): products already in the collection are skipped; the response is the collection as stored.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Products are in the collection (added now or already there)",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreCollectionResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "403", description = "STAFF: only the OWNER or a MANAGER of the store", content = @Content),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: the caller's membership is being changed, nothing written; try again (Retry-After)", content = @Content),
            @ApiResponse(responseCode = "400", description = "A product id is missing", content = @Content),
            @ApiResponse(responseCode = "404", description = "Store or collection not found, or a product is not in this store", content = @Content),
            @ApiResponse(responseCode = "409", description = "Changed by another request at the same time; try again", content = @Content),
            @ApiResponse(responseCode = "422", description = "Empty list", content = @Content)
    })
    @PostMapping("/merchants/{merchantId}/stores/{storeId}/collections/{collectionId}/add-products")
    @ResponseStatus(HttpStatus.OK)
    public StoreCollectionResponse addProducts(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable UUID storeId,
            @Parameter(description = "Collection ID", required = true) @PathVariable UUID collectionId,
            @Parameter(description = "List of Product IDs to add", required = true) @RequestParam List<UUID> productIds) {
        AddProductCollectionCmd cmd = AddProductCollectionCmd.builder()
                .merchantId(MerchantId.of(merchantId))
                .storeId(StoreId.of(storeId))
                .actor(actor)
                .storeCollectionId(StoreCollectionId.of(collectionId))
                .productIds(productIds.stream()
                        .map(ProductId::of).toList())
                .build();

        StoreCollectionDto storeCollectionDto = addProductCollectionUseCase.addProductsToCollection(cmd);

        return restMapper.fromDtoToResponse(storeCollectionDto);
    }

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Remove products from collection", description = "Removes one or more products from an existing collection. "
            + "Idempotent (BR-CAT-15): products not in the collection (including ids of other stores' products) are skipped; "
            + "the response is the collection as stored.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Products are not in the collection (removed now or never there)",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreCollectionResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "403", description = "STAFF: only the OWNER or a MANAGER of the store", content = @Content),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: the caller's membership is being changed, nothing written; try again (Retry-After)", content = @Content),
            @ApiResponse(responseCode = "400", description = "A product id is missing", content = @Content),
            @ApiResponse(responseCode = "404", description = "Store or collection not found", content = @Content),
            @ApiResponse(responseCode = "409", description = "Changed by another request at the same time; try again", content = @Content),
            @ApiResponse(responseCode = "422", description = "Empty list", content = @Content)
    })
    @PostMapping("/merchants/{merchantId}/stores/{storeId}/collections/{collectionId}/remove-products")
    @ResponseStatus(HttpStatus.OK)
    public StoreCollectionResponse removeProducts(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable UUID storeId,
            @Parameter(description = "Collection ID", required = true) @PathVariable UUID collectionId,
            @Parameter(description = "List of Product IDs to remove", required = true) @RequestParam List<UUID> productIds) {
        RemoveProductCollectionCmd cmd = RemoveProductCollectionCmd.builder()
                .merchantId(MerchantId.of(merchantId))
                .storeId(StoreId.of(storeId))
                .actor(actor)
                .storeCollectionId(StoreCollectionId.of(collectionId))
                .productIds(productIds.stream()
                        .map(ProductId::of).toList())
                .build();

        StoreCollectionDto storeCollectionDto = removeProductCollectionUseCase.removeProducts(cmd);

        return restMapper.fromDtoToResponse(storeCollectionDto);
    }
}
