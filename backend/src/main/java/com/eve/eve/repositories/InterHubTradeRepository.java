package com.eve.eve.repositories;

import com.eve.eve.models.InterHubTrade;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public interface InterHubTradeRepository extends JpaRepository<InterHubTrade, Long>, JpaSpecificationExecutor<InterHubTrade> {

    /** The newest day this route has rows for; null if it has none. */
    @Query("SELECT MAX(t.tradeDate) FROM InterHubTrade t WHERE t.fromHub = :fromHub AND t.toHub = :toHub")
    LocalDate findLatestTradeDate(@Param("fromHub") String fromHub, @Param("toHub") String toHub);

    /** When each hub's data used for this route and day was collected: [from, to]. */
    @Query("SELECT MAX(t.fromSnapshotAt), MAX(t.toSnapshotAt) FROM InterHubTrade t "
            + "WHERE t.fromHub = :fromHub AND t.toHub = :toHub AND t.tradeDate = :tradeDate")
    List<Object[]> findSnapshotTimes(@Param("fromHub") String fromHub, @Param("toHub") String toHub,
                                     @Param("tradeDate") LocalDate tradeDate);

    // The Item field is "type_id" (underscore), which a derived query name would read as a
    // nested-property path, so this is JPQL like ItemSnapshotRepository's.
    @Query("SELECT t FROM InterHubTrade t WHERE t.item.type_id = :typeId AND t.fromHub = :fromHub "
            + "AND t.toHub = :toHub AND t.tradeDate >= :since ORDER BY t.tradeDate ASC")
    List<InterHubTrade> findHistory(@Param("typeId") Integer typeId, @Param("fromHub") String fromHub,
                                    @Param("toHub") String toHub, @Param("since") LocalDate since);

    /** {@link #findSnapshotTimes} as {from, to}; both null when the route has no rows that day. */
    default LocalDateTime[] snapshotTimes(String fromHub, String toHub, LocalDate tradeDate) {
        List<Object[]> rows = findSnapshotTimes(fromHub, toHub, tradeDate);
        if (rows.isEmpty() || rows.get(0) == null) {
            return new LocalDateTime[]{null, null};
        }
        Object[] row = rows.get(0);
        return new LocalDateTime[]{(LocalDateTime) row[0], (LocalDateTime) row[1]};
    }
}
