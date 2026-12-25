package com.dotran.oms.store.infrastructure.persistence.jpa;

import com.dotran.oms.store.domain.enums.MerchantStatus;
import com.dotran.oms.store.infrastructure.persistence.entity.MerchantEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface SpringDataMerchantRepository extends JpaRepository<MerchantEntity, UUID> {

    boolean existsByCode(String code);

    @Query("select m.id as id, m.status as status from MerchantEntity m where m.id in :ids")
    List<IdAndStatus> findStatuses(@Param("ids") Collection<UUID> ids);

    interface IdAndStatus {
        UUID getId();

        MerchantStatus getStatus();
    }
}
