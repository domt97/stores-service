package com.dotran.oms.store.infrastructure.persistence.jpa;

import com.dotran.oms.store.infrastructure.persistence.entity.StoreEntity;
import com.dotran.oms.store.domain.enums.StoreStatus;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SpringDataStoreRepository extends JpaRepository<StoreEntity, UUID> {

    @EntityGraph(attributePaths = {"address", "config", "businessHours"})
    Optional<StoreEntity> findByMerchantIdAndId(UUID merchantId, UUID id);

    /** Both lists narrow the read; the caller keeps the exact pairs. The graph avoids one query per store for each part. */
    @EntityGraph(attributePaths = {"address", "config", "businessHours"})
    List<StoreEntity> findByMerchantIdInAndIdIn(Collection<UUID> merchantIds, Collection<UUID> ids);

    @Modifying
    @Query("UPDATE StoreEntity s SET s.status = :status WHERE s.merchantId = :merchantId and s.id = :storeId")
    int updateStoreStatus(@Param("merchantId") UUID merchantId, @Param("storeId") UUID storeId, @Param("status") StoreStatus status);

    @Query("SELECT c.currency FROM StoreConfigEntity c WHERE c.store.merchantId = :merchantId AND c.store.id = :storeId")
    Optional<String> findCurrency(@Param("merchantId") UUID merchantId, @Param("storeId") UUID storeId);

    boolean existsByMerchantIdAndId(UUID merchantId, UUID id);
}
