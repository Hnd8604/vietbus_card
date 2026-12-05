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

    /** Số tiền thu được trong một ngày trên một tuyến. */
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

    Optional<TransactionEntity> findFirstByCardIdOrderByTxCounterDesc(String cardId);

    List<TransactionEntity> findByCardIdOrderByTxCounterAsc(String cardId);

    /** Các thẻ có giao dịch từ trước khi có chức năng dựng chuyến đi. */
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
     * Cờ của bản ghi BUY_PASS mang loại vé tháng; vé liên tuyến tính vào tuyến 0. Các lần mua mà bên phát hành
     * chưa từng ký không tính là doanh thu.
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

    /** Các bản ghi đứng sau một dòng {@link #sumFares}, cho ngày mà mã tuyến thay đổi. */
    @Query("""
            select t from TransactionEntity t
            where t.routeId = :route and t.farePart > 0 and t.txTime >= :start and t.txTime < :end""")
    List<TransactionEntity> findFares(int route, LocalDateTime start, LocalDateTime end);

    /** Các bản ghi đứng sau một dòng {@link #sumPenalties}. */
    @Query("""
            select t from TransactionEntity t
            where t.penaltyRouteId = :route and t.penaltyPart > 0 and t.txTime >= :start and t.txTime < :end""")
    List<TransactionEntity> findPenalties(int route, LocalDateTime start, LocalDateTime end);

    /** Các bản ghi đứng sau một dòng {@link #sumPasses} của vé tháng một tuyến. */
    @Query("""
            select t from TransactionEntity t
            where t.txType = com.buscard.common.CardConstants.TxType.BUY_PASS and t.amount > 0 and t.flags <> 2
              and (t.anomaly is null or t.anomaly not like '%UNAUTHORIZED_PASS%')
              and t.routeId = :route and t.txTime >= :start and t.txTime < :end""")
    List<TransactionEntity> findPasses(int route, LocalDateTime start, LocalDateTime end);

    /** Số tiền thực sự nộp vào: không tính phiếu chuyển, không tính lần nạp bên phát hành chưa từng cho phép. */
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
