package com.dotran.oms.store.infrastructure.rest.mapper;

import com.dotran.oms.store.infrastructure.rest.dto.request.UpdateProductSkuRequest;
import com.dotran.oms.store.infrastructure.rest.dto.request.UpdateStoreProductRequest;
import com.dotran.oms.store.application.command.storeproduct.UpdateProductSkuCmd;
import com.dotran.oms.store.application.command.storeproduct.UpdateStoreProductCmd;
import com.dotran.oms.core.util.CollectionUtils;
import com.dotran.oms.store.application.command.storeproduct.CreateStoreProductCmd;
import com.dotran.oms.store.application.command.storeproduct.ProductSkuCmd;
import com.dotran.oms.store.application.dto.StoreProductDetailDto;
import com.dotran.oms.store.application.dto.StoreProductReviewDto;
import com.dotran.oms.store.common.mapper.InternalIdMapper;
import com.dotran.oms.store.infrastructure.rest.dto.request.CreateProductSkuRequest;
import com.dotran.oms.store.infrastructure.rest.dto.request.CreateStoreProductRequest;
import com.dotran.oms.store.infrastructure.rest.dto.response.StoreProductPreviewResponse;
import com.dotran.oms.store.infrastructure.rest.dto.response.StoreProductResponse;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;

@Mapper(componentModel = "spring", uses = InternalIdMapper.class)
public abstract class StoreProductRestMapper {

    @Autowired
    protected InternalIdMapper idMapper;

    @Mapping(target = "categoryId", expression = "java(idMapper.toCategoryId(request.getCategoryId()))")
    @Mapping(target = "skus", source = "skus", qualifiedByName = "fromCreateProductSkuRequestList")
    @Mapping(target = "actor", ignore = true) // set by the controller
    public abstract CreateStoreProductCmd fromCreateRequestToCmd(CreateStoreProductRequest request);

    @Mapping(target = "sku", expression = "java(idMapper.toSKU(request.getSku()))")
    public abstract ProductSkuCmd fromCreateProductSkuRequest(CreateProductSkuRequest request);

    @Named("fromCreateProductSkuRequestList")
    public List<ProductSkuCmd> fromCreateProductSkuRequestList(List<CreateProductSkuRequest> request) {
        if (CollectionUtils.isEmpty(request)) {
            return new ArrayList<>();
        }
        return request.stream().map(this::fromCreateProductSkuRequest).toList();
    }

    @Mapping(target = "categoryId", expression = "java(idMapper.toCategoryId(request.getCategoryId()))")
    @Mapping(target = "skus", source = "skus", qualifiedByName = "fromUpdateProductSkuRequestList")
    @Mapping(target = "merchantId", ignore = true)
    @Mapping(target = "storeId", ignore = true)
    @Mapping(target = "productId", ignore = true)
    @Mapping(target = "actor", ignore = true) // set by the controller
    public abstract UpdateStoreProductCmd fromUpdateRequestToCmd(UpdateStoreProductRequest request);

    @Mapping(target = "sku", expression = "java(idMapper.toSKU(request.getSku()))")
    public abstract UpdateProductSkuCmd fromUpdateProductSkuRequest(UpdateProductSkuRequest request);

    @Named("fromUpdateProductSkuRequestList")
    public List<UpdateProductSkuCmd> fromUpdateProductSkuRequestList(List<UpdateProductSkuRequest> request) {
        if (request == null) {
            return null;
        }
        return request.stream().map(this::fromUpdateProductSkuRequest).toList();
    }

    public abstract StoreProductResponse toStoreProductResponse(StoreProductDetailDto dto);

    public abstract StoreProductPreviewResponse toStoreProductPreviewResponse(StoreProductReviewDto dto);
}
