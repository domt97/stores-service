package com.dotran.oms.store.domain.event;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Payload of {@code MerchantMemberChanged} (oms-workspace contracts/events): the member's full snapshot after a write,
 * {@code version} the committed one. No email, name or phone, and never who made the change (BR-USR-07).
 */
@Getter
@Builder
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MerchantMemberChangedEvent {

    private UUID eventId;
    @Builder.Default
    private String eventType = "MerchantMemberChanged";
    private Instant occurredAt;

    private UUID merchantId;
    private UUID memberId;
    private String userId;
    private String role;
    private boolean allStores;
    private List<UUID> storeIds;
    private String status;
    private long version;
}
