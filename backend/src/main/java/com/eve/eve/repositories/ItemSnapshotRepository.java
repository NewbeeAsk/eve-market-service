package com.eve.eve.repositories;

import com.eve.eve.models.ItemSnapshot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.Date;
import java.util.List;

public interface ItemSnapshotRepository extends JpaRepository<ItemSnapshot, Integer>, JpaSpecificationExecutor<ItemSnapshot> {

    /**
     * Hand-written JPQL rather than a derived method name: the Item field is "type_id" (underscore),
     * which Spring Data's derived-query parser would treat as a nested-property separator. Same
     * reasoning as ItemRepository.findHistorySince.
     *
     * eve-034: scoped by hub too - without this, a type_id's history would silently blend
     * snapshots from all 5 trade hubs into one series.
     */
    @Query("SELECT s FROM ItemSnapshot s WHERE s.item.type_id = :typeId AND s.hub = :hub AND s.date >= :since ORDER BY s.date ASC")
    List<ItemSnapshot> findHistorySince(@Param("typeId") Integer typeId, @Param("hub") String hub, @Param("since") Date since);

    /** eve-043: the current (is_latest) snapshot of each given type_id at one hub - the appraisal's prices. */
    @Query("SELECT s FROM ItemSnapshot s WHERE s.hub = :hub AND s.latest = true AND s.item.type_id IN :typeIds")
    List<ItemSnapshot> findLatestAtHub(@Param("hub") String hub, @Param("typeIds") Collection<Integer> typeIds);
}
