package com.dotran.oms.store.common.id;

import com.dotran.oms.core.domain.id.BaseId;
import lombok.Getter;

import java.util.UUID;

/** A merchant membership; stable per (merchant, user): a removed member who rejoins keeps it. */
@Getter
public class MerchantMemberId extends BaseId<UUID> {

    public MerchantMemberId(UUID value) {
        super(value);
    }

    public static MerchantMemberId of(UUID value) {
        return new MerchantMemberId(value);
    }

    public static MerchantMemberId generateId() {
        return new MerchantMemberId(UUID.randomUUID());
    }
}
