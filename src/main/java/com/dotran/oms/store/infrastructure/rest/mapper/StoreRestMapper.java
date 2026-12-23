package com.dotran.oms.store.infrastructure.rest.mapper;

import com.dotran.oms.store.application.command.store.AddStoreAvailabilityCmd;
import com.dotran.oms.store.application.command.store.CloseStoreCmd;
import com.dotran.oms.store.application.command.store.CreateStoreCmd;
import com.dotran.oms.store.application.command.storeconfig.UpdateBusinessHourCmd;
import com.dotran.oms.store.application.command.storeconfig.UpdateStoreConfigCmd;
import com.dotran.oms.store.application.dto.StoreAvailabilityDto;
import com.dotran.oms.store.application.dto.StoreDetailDto;
import com.dotran.oms.store.common.mapper.InternalIdMapper;
import com.dotran.oms.store.infrastructure.rest.dto.request.AddStoreAvailabilityRequest;
import com.dotran.oms.store.infrastructure.rest.dto.request.BusinessHourRequest;
import com.dotran.oms.store.infrastructure.rest.dto.request.CreateStoreRequest;
import com.dotran.oms.store.infrastructure.rest.dto.request.UpdateStoreConfigRequest;
import com.dotran.oms.store.infrastructure.rest.dto.response.StoreAvailabilityResponse;
import com.dotran.oms.store.infrastructure.rest.dto.response.StoreDetailResponse;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.UUID;

@Mapper(componentModel = "spring", uses = InternalIdMapper.class)
public abstract class StoreRestMapper {

    @Autowired
    protected InternalIdMapper idMapper;

    @Mapping(target = "merchantId", ignore = true) // taken from the path by the controller
    @Mapping(target = "ownerId", expression = "java(idMapper.toCustomerId(request.getOwnerId()))")
    @Mapping(target = "actor", ignore = true) // set by the controller
    public abstract CreateStoreCmd fromRequestToCmd(CreateStoreRequest request);

    @Mapping(target = "storeId", expression = "java(idMapper.toStoreId(storeId))")
    @Mapping(target = "merchantId", expression = "java(idMapper.toMerchantId(merchantId))")
    @Mapping(target = "actor", ignore = true) // set by the controller
    public abstract CloseStoreCmd fromRequestToCloseStoreCmd(UUID merchantId, UUID storeId);

    public abstract UpdateBusinessHourCmd fromRequestToUpdateBusinessHourCmd(BusinessHourRequest request);

    public abstract List<UpdateBusinessHourCmd> fromListRequestToUpdateBusinessHourCmd(List<BusinessHourRequest> request);

    public abstract UpdateStoreConfigCmd fromUpdateStoreConfigToCmd(UpdateStoreConfigRequest updateStoreConfigRequest);

    @Mapping(target = "actor", ignore = true) // set by the controller
    public abstract AddStoreAvailabilityCmd fromRequestToAddStoreAvailabilityCmd(AddStoreAvailabilityRequest request);

    public abstract StoreDetailResponse toStoreDetailResponse(StoreDetailDto dto);

    public abstract StoreAvailabilityResponse toStoreAvailabilityResponse(StoreAvailabilityDto dto);
}
