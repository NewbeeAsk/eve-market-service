package com.eve.eve.repositories;

import com.eve.eve.models.Item;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

public interface ItemRepository extends JpaRepository<Item, Integer> {

    // eve-038: ids only (not whole entities) so the startup reconcile can diff ~55k universe
    // type_ids against the table cheaply.
    @Query("select i.type_id from Item i")
    List<Integer> findAllTypeIds();

    // eve-043: rows the seeder still has to backfill packaged_volume for. Types with a snapshot
    // (i.e. ones that actually trade) come first, so the appraisal page gets volumes for the
    // items people paste long before the ~54k-row backfill finishes.
    @Query("select i.type_id from Item i where i.packagedVolume is null "
            + "order by case when exists (select 1 from ItemSnapshot s where s.item = i) then 0 else 1 end, i.type_id")
    List<Integer> findTypeIdsWithoutPackagedVolume();

    @Modifying
    @Transactional
    @Query("update Item i set i.packagedVolume = :volume where i.type_id = :typeId")
    int updatePackagedVolume(@Param("typeId") Integer typeId, @Param("volume") Double volume);

    // eve-043: the appraisal page matches pasted names case-insensitively. Several type_ids can
    // share a name (unpublished copies), so this returns every match and the caller picks one.
    @Query("select i from Item i where lower(i.name) in :names")
    List<Item> findByLowerNameIn(@Param("names") Collection<String> names);
}
