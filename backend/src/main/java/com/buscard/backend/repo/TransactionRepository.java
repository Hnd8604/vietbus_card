package com.buscard.backend.repo;

import com.buscard.backend.domain.TransactionEntity;
import com.buscard.common.CardConstants.TxType;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

public interface TransactionRepository extends JpaRepository<TransactionEntity, Long>,
        JpaSpecificationExecutor<TransactionEntity> {

    /** Amount collected on one day for one route. */
    interface DailyAmount {
        LocalDate getDay();

        int getRoute();

        long getTotal();
    }

    Optional<TransactionEntity> findByCardIdAndTxCounter(String cardId, long txCounter);

    List<TransactionEntity> findByCardIdAndTxTypeOrderByTxCounterAsc(String cardId, TxType txType);

    @Query("select t.txCounter from TransactionEntity t where t.cardId = :cardId order by t.txCounter")
    List<Long> findCounters(String cardId);

    boolean existsByRouteId(int routeId);

    boolean existsByRouteIdAndStationId(int routeId, int stationId);

    List<TransactionEntity> findByCardIdOrderByTxCounterDesc(String cardId);

    List<TransactionEntity> findByCardIdOrderByTxCounterAsc(String cardId);

    /** Cards whose transactions predate trip building. */
    @Query("select distinct t.cardId from TransactionEntity t where t.farePart is null")
    List<String> findCardIdsWithoutTrips();

    @Query("""
            select cast(t.txTime as LocalDate) as day, t.routeId as route, sum(t.farePart) as total
            from TransactionEntity t where t.farePart > 0 and t.txTime >= :start and t.txTime < :end
            group by cast(t.txTime as LocalDate), t.routeId""")
    List<DailyAmount> sumFares(LocalDateTime start, LocalDateTime end);

    @Query("""
            select cast(t.txTime as LocalDate) as day, t.penaltyRouteId as route, sum(t.penaltyPart) as total
            from TransactionEntity t where t.penaltyPart > 0 and t.txTime >= :start and t.txTime < :end
            group by cast(t.txTime as LocalDate), t.penaltyRouteId""")
    List<DailyAmount> sumPenalties(LocalDateTime start, LocalDateTime end);

    /**
     * The flags of a BUY_PASS record carry the pass type; interline passes count under route 0. Purchases the issuer
     * never signed are not revenue.
     */
    @Query("""
            select cast(t.txTime as LocalDate) as day,
                   (case when t.flags = 2 then 0 else t.routeId end) as route, sum(t.amount) as total
            from TransactionEntity t
            where t.txType = com.buscard.common.CardConstants.TxType.BUY_PASS and t.amount > 0
              and (t.anomaly is null or t.anomaly not like '%UNAUTHORIZED_PASS%')
              and t.txTime >= :start and t.txTime < :end
            group by cast(t.txTime as LocalDate), t.flags, t.routeId""")
    List<DailyAmount> sumPasses(LocalDateTime start, LocalDateTime end);

    /** The records behind one {@link #sumFares} row, for a day when the route's code changed. */
    @Query("""
            select t from TransactionEntity t
            where t.routeId = :route and t.farePart > 0 and t.txTime >= :start and t.txTime < :end""")
    List<TransactionEntity> findFares(int route, LocalDateTime start, LocalDateTime end);

    /** The records behind one {@link #sumPenalties} row. */
    @Query("""
            select t from TransactionEntity t
            where t.penaltyRouteId = :route and t.penaltyPart > 0 and t.txTime >= :start and t.txTime < :end""")
    List<TransactionEntity> findPenalties(int route, LocalDateTime start, LocalDateTime end);

    /** The records behind one {@link #sumPasses} row of a single-route pass. */
    @Query("""
            select t from TransactionEntity t
            where t.txType = com.buscard.common.CardConstants.TxType.BUY_PASS and t.amount > 0 and t.flags <> 2
              and (t.anomaly is null or t.anomaly not like '%UNAUTHORIZED_PASS%')
              and t.routeId = :route and t.txTime >= :start and t.txTime < :end""")
    List<TransactionEntity> findPasses(int route, LocalDateTime start, LocalDateTime end);

    /** Money actually paid in: no transfers, no top-ups the issuer never authorized. */
    @Query("""
            select coalesce(sum(t.amount), 0) from TransactionEntity t
            where t.txType = com.buscard.common.CardConstants.TxType.TOP_UP and t.transfer = false
              and (t.anomaly is null or t.anomaly not like '%UNAUTHORIZED_TOP_UP%')
              and t.txTime >= :start and t.txTime < :end""")
    long sumTopUps(LocalDateTime start, LocalDateTime end);

    @Query("""
            select count(t) from TransactionEntity t
            where t.anomaly is not null and t.txTime >= :start and t.txTime < :end""")
    long countAnomalies(LocalDateTime start, LocalDateTime end);
}
