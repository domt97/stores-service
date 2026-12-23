package com.dotran.oms.store.infrastructure.rest.mapper;

import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.store.application.command.collection.CreateStoreCollectionCmd;
import com.dotran.oms.store.application.dto.StoreCollectionDto;
import com.dotran.oms.store.infrastructure.rest.dto.request.UpsertStoreCollectionRequest;
import com.dotran.oms.store.infrastructure.rest.dto.response.StoreCollectionResponse;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Mapper(componentModel = "spring")
public interface StoreCollectionRestMapper {

    @Mapping(target = "productIds", source = "productIds", qualifiedByName = "mapProductIds")
    @Mapping(target = "actor", ignore = true) // set by the controller
    CreateStoreCollectionCmd fromRequestToCreateCmd(UpsertStoreCollectionRequest request);

    @Named("mapProductIds")
    default List<ProductId> mapProductIds(List<UUID> productIds) {
        if (productIds == null) {
            return null;
        }
        List<ProductId> productIdList = new ArrayList<>();
        for (UUID productId : productIds) {
            productIdList.add(ProductId.of(productId));
        }

        return productIdList;
    }

    StoreCollectionResponse fromDtoToResponse(StoreCollectionDto storeCollectionDto);
}
