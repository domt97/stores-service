package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.domain.page.DomainPageRequest;
import com.dotran.oms.core.domain.page.PagedResult;
import com.dotran.oms.core.io.template.imp.ImportResult;
import com.dotran.oms.core.security.CurrentUser;
import com.dotran.oms.store.application.command.impex.CreateImportUploadCmd;
import com.dotran.oms.store.application.command.impex.ImportStoreProductCmd;
import com.dotran.oms.store.application.command.storeproduct.CreateStoreProductCmd;
import com.dotran.oms.store.application.command.storeproduct.SearchProductCmd;
import com.dotran.oms.store.application.command.storeproduct.UpdateStoreProductCmd;
import com.dotran.oms.store.application.dto.StoreProductDetailDto;
import com.dotran.oms.store.application.dto.StoreProductReviewDto;
import com.dotran.oms.store.application.dto.impex.ImportUploadDto;
import com.dotran.oms.store.application.usecase.impex.CreateImportUploadUseCase;
import com.dotran.oms.store.application.usecase.impex.ImportStoreProductUseCase;
import com.dotran.oms.store.application.usecase.storeproduct.CreateStoreProductUseCase;
import com.dotran.oms.store.application.usecase.storeproduct.GetStoreProductDetailUseCase;
import com.dotran.oms.store.application.usecase.storeproduct.SearchProductUseCase;
import com.dotran.oms.store.application.usecase.storeproduct.UpdateStoreProductUseCase;
import com.dotran.oms.store.infrastructure.rest.dto.request.CreateImportUploadRequest;
import com.dotran.oms.store.infrastructure.rest.dto.request.CreateStoreProductRequest;
import com.dotran.oms.store.infrastructure.rest.dto.request.ImportStoreProductsRequest;
import com.dotran.oms.store.infrastructure.rest.dto.request.UpdateStoreProductRequest;
import com.dotran.oms.store.infrastructure.rest.dto.response.ImportUploadResponse;
import com.dotran.oms.store.infrastructure.rest.dto.response.StoreProductPreviewResponse;
import com.dotran.oms.store.infrastructure.rest.dto.response.StoreProductResponse;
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
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.dotran.oms.store.common.id.StoreCollectionId;

import java.util.UUID;

@Tag(name = "Store Product Management", description = "APIs for managing products within a store, including creation, retrieval and listing")
@WebAdapter
@RestController
@RequestMapping(value = "/v1/store")
@RequiredArgsConstructor
@Slf4j
public class StoreProductController {

    private final CreateStoreProductUseCase createStoreProductUseCase;
    private final UpdateStoreProductUseCase updateStoreProductUseCase;
    private final GetStoreProductDetailUseCase getStoreProductDetailUseCase;
    private final SearchProductUseCase searchProductUseCase;
    private final ImportStoreProductUseCase importStoreProductUseCase;
    private final CreateImportUploadUseCase createImportUploadUseCase;
    private final StoreProductRestMapper storeProductRestMapper;

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Create a new product", description = "Creates a new product in the specified store with SKUs and images")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "201", description = "Product created successfully",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreProductResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "403", description = "STAFF: only the OWNER or a MANAGER of the store", content = @Content),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: the caller's membership is being changed, nothing written; try again (Retry-After)", content = @Content),
            @ApiResponse(responseCode = "409", description = "A SKU code is already used by another product of the store", content = @Content),
            @ApiResponse(responseCode = "400", description = "Invalid request body, a currency that is not a 3-letter code or not the store's, a store without a usable currency, a negative price, more than 2 decimals, or a VND price that is not whole", content = @Content),
            @ApiResponse(responseCode = "404", description = "Merchant not found, or store not found for this merchant", content = @Content)
    })
    @PostMapping("/merchants/{merchantId}/stores/{storeId}/products")
    @ResponseStatus(HttpStatus.CREATED)
    public StoreProductResponse create(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable UUID storeId,
            @RequestBody @Valid CreateStoreProductRequest request) {
        CreateStoreProductCmd createStoreProductCmd = storeProductRestMapper.fromCreateRequestToCmd(request);
        createStoreProductCmd.setMerchantId(MerchantId.of(merchantId));
        createStoreProductCmd.setStoreId(StoreId.of(storeId));
        createStoreProductCmd.setActor(actor);

        StoreProductDetailDto storeProductDetailDto = createStoreProductUseCase.createProduct(createStoreProductCmd);

        return storeProductRestMapper.toStoreProductResponse(storeProductDetailDto);
    }

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Update a product",
            description = "Full replace of a product: details, status, images and SKUs. Send the version from the last GET. "
                    + "SKUs are matched by code; codes left out are removed (their codes stay reserved in the store) and "
                    + "codes sent again are restored. Omitted optional fields are cleared. A body equal to the current state "
                    + "returns 200 without writing; every SKU in it must pass the SKU price rule, so a stored SKU that "
                    + "breaks the rule must be corrected (400). Publishes ProductUpdated.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Product updated (or already in the requested state)",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreProductResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "403", description = "STAFF: only the OWNER or a MANAGER of the store", content = @Content),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: the caller's membership is being changed, nothing written; try again (Retry-After)", content = @Content),
            @ApiResponse(responseCode = "400", description = "Invalid body: a price that is not in the store's currency, a store without a usable currency, limits (100 SKUs, 20 images, 5000-character description), "
                    + "duplicate or blank SKU codes, a SKU id that does not match its code, or the SKU price rule", content = @Content),
            @ApiResponse(responseCode = "404", description = "Merchant, store or product not found", content = @Content),
            @ApiResponse(responseCode = "409", description = "The product changed since the given version, or a SKU code is used by "
                    + "another product of the store", content = @Content),
            @ApiResponse(responseCode = "422", description = "Status change not allowed (never back to DRAFT; ACTIVE needs an ACTIVE SKU)",
                    content = @Content)
    })
    @PutMapping("/merchants/{merchantId}/stores/{storeId}/products/{productId}")
    @ResponseStatus(HttpStatus.OK)
    public StoreProductResponse update(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable UUID storeId,
            @Parameter(description = "Product ID", required = true) @PathVariable UUID productId,
            @RequestBody @Valid UpdateStoreProductRequest request) {
        UpdateStoreProductCmd cmd = storeProductRestMapper.fromUpdateRequestToCmd(request);
        cmd.setMerchantId(MerchantId.of(merchantId));
        cmd.setStoreId(StoreId.of(storeId));
        cmd.setProductId(ProductId.of(productId));
        cmd.setActor(actor);

        return storeProductRestMapper.toStoreProductResponse(updateStoreProductUseCase.updateProduct(cmd));
    }

    @Operation(summary = "Get product details", description = "Retrieves detailed information about a specific product including SKUs and images")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Product found",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StoreProductResponse.class))),
            @ApiResponse(responseCode = "404", description = "Product not found", content = @Content)
    })
    @GetMapping("/merchants/{merchantId}/stores/{storeId}/products/{productId}")
    @ResponseStatus(HttpStatus.OK)
    public StoreProductResponse getProductDetails(
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable UUID storeId,
            @Parameter(description = "Product ID", required = true) @PathVariable UUID productId) {
        StoreProductDetailDto storeProductDetailDto = getStoreProductDetailUseCase
                .getProductById(merchantId, storeId, productId);

        return storeProductRestMapper.toStoreProductResponse(storeProductDetailDto);
    }

    @Operation(summary = "Search list store products", description = "Retrieves a paginated list of products for a specific store")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Products retrieved successfully",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = PagedResult.class))),
            @ApiResponse(responseCode = "400", description = "Invalid page number or size, sort field or direction", content = @Content),
            @ApiResponse(responseCode = "404", description = "Store not found, or notInCollectionId is not a collection of this store", content = @Content)
    })
    @GetMapping("/merchants/{merchantId}/stores/{storeId}/products/search")
    @ResponseStatus(HttpStatus.OK)
    public PagedResult<StoreProductPreviewResponse> getStoreProducts(
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Store ID", required = true) @PathVariable UUID storeId,
            @Parameter(description = "Page size", example = "10") @RequestParam(defaultValue = "10") Integer pageSize,
            @Parameter(description = "Page number", example = "0") @RequestParam(defaultValue = "0") Integer pageNumber,
            @Parameter(description = "Sort field: createdAt (default, DESC), updatedAt, name or id; id is always the last sort key", example = "createdAt") @RequestParam(required = false) String sortBy,
            @Parameter(description = "Sort direction", example = "DESC") @RequestParam(required = false) String direction,
            @Parameter(description = "Leave out the products already in this collection of the store") @RequestParam(required = false) UUID notInCollectionId) {
        // No upper bound here: the storefront relies on larger pages (oms-workspace integration.md, Front-end consumers).
        RestPaging.check(pageNumber, pageSize);
        SearchProductCmd searchProductCmd = SearchProductCmd.builder()
                .merchantId(MerchantId.of(merchantId))
                .storeId(StoreId.of(storeId))
                .notInCollectionId(notInCollectionId == null ? null : StoreCollectionId.of(notInCollectionId))
                .build();
        DomainPageRequest pageRequest = DomainPageRequest.builder()
                .pageNumber(pageNumber)
                .pageSize(pageSize)
                .sortBy(sortBy)
                .direction(direction)
                .build();

        PagedResult<StoreProductReviewDto> storeProductReviewDtos = searchProductUseCase
                .search(searchProductCmd, pageRequest);

        return storeProductReviewDtos.map(storeProductRestMapper::toStoreProductPreviewResponse);
    }

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Import store products",
            description = "Imports products from an Excel (.xlsx) file in the store's import folder in S3 "
                    + "({merchantId}/{storeId}/imports/{fileName} in the server's bucket; the client sends only the file "
                    + "name, BR-CAT-16): sheets Product, Product SKU and Product Image. "
                    + "Limits (BR-CAT-13): 5 MB, 1,000 product rows, 10,000 SKU rows, 20,000 image rows; one import per store "
                    + "at a time. All or nothing: FAILED means nothing was written.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "SUCCESS, or FAILED with nothing written: a rule broken by the "
                    + "file's content (message says which) or an internal error (generic message)",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ImportResult.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "403", description = "STAFF: only the OWNER or a MANAGER of the store", content = @Content),
            @ApiResponse(responseCode = "400", description = "The store has no usable currency in its settings, or the file can't be read as an import file: too large, too many "
                    + "rows, too much text or formatting, missing sheet, bad header, a cell that is not a valid number or id; "
                    + "or a fileName that is not a plain file name (1-255 UTF-8 bytes, no / or \\, no control characters, "
                    + "not . or ..)", content = @Content),
            @ApiResponse(responseCode = "404", description = "Merchant not found, store not found for this merchant, or the "
                    + "file is not in the store's import folder", content = @Content),
            @ApiResponse(responseCode = "422", description = "Not an Excel (.xlsx) file, or a corrupt file", content = @Content),
            @ApiResponse(responseCode = "409", description = "An import for this store is already running", content = @Content),
            @ApiResponse(responseCode = "500", description = "Import bucket missing, access denied, or a temporary storage "
                    + "error", content = @Content),
            @ApiResponse(responseCode = "503", description = "The server stayed busy with other imports; retry after the "
                    + "Retry-After seconds; with the code MEMBER_BUSY: the caller's membership is being changed, nothing "
                    + "written, try again", content = @Content)
    })
    @PostMapping("/merchants/{merchantId}/stores/{storeId}/products/import")
    @ResponseStatus(HttpStatus.OK)
    public ImportResult importProducts(@CurrentUser UserId actor,
            @Parameter(description = "Merchant id") @PathVariable UUID merchantId,
                                       @Parameter(description = "Store id (must belong to the merchant)") @PathVariable UUID storeId,
                                       @Valid @RequestBody ImportStoreProductsRequest request) {

        ImportStoreProductCmd importStoreProductCmd = ImportStoreProductCmd.builder()
                .merchantId(MerchantId.of(merchantId))
                .storeId(StoreId.of(storeId))
                .fileName(request.getFileName())
                .actor(actor)
                .build();

        return importStoreProductUseCase.execute(importStoreProductCmd);
    }

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Get a presigned upload for an import file",
            description = "Returns a URL valid for 15 minutes (BR-CAT-17) to PUT one .xlsx file of exactly sizeBytes "
                    + "straight to the store's import folder in S3, with the returned headers; then call the import "
                    + "with the returned fileName. 200, not 201: nothing is stored by this call. Uploaded files are "
                    + "deleted after 7 days.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Upload URL, headers to send, file name and expiry",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ImportUploadResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token", content = @Content),
            @ApiResponse(responseCode = "403", description = "STAFF: only the OWNER or a MANAGER of the store", content = @Content),
            @ApiResponse(responseCode = "400", description = "sizeBytes missing, not a whole number, below 1 or above the "
                    + "import limit (5 MB, BR-CAT-13)", content = @Content),
            @ApiResponse(responseCode = "404", description = "Merchant not found, or store not found for this merchant",
                    content = @Content)
    })
    @PostMapping("/merchants/{merchantId}/stores/{storeId}/products/import-uploads")
    public ResponseEntity<ImportUploadResponse> createImportUpload(@CurrentUser UserId actor,
            @Parameter(description = "Merchant id") @PathVariable UUID merchantId,
            @Parameter(description = "Store id (must belong to the merchant)") @PathVariable UUID storeId,
            @Valid @RequestBody CreateImportUploadRequest request) {

        ImportUploadDto upload = createImportUploadUseCase.create(CreateImportUploadCmd.builder()
                .merchantId(MerchantId.of(merchantId))
                .storeId(StoreId.of(storeId))
                .sizeBytes(request.getSizeBytes().longValueExact())
                .actor(actor)
                .build());

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new ImportUploadResponse(upload.fileName(), upload.uploadUrl(), upload.method(), upload.headers(),
                        upload.expiresAt(), upload.maxBytes()));
    }
}
