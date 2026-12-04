package com.buscard.backend.repo;

import com.buscard.backend.domain.TripEntity;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;

public interface TripRepository extends JpaRepository<TripEntity, Long>, JpaSpecificationExecutor<TripEntity> {

    interface RideCount {
        LocalDate getDay();

        int getRoute();

        long getRides();

        long getPassRides();
    }

    List<TripEntity> findByCardId(String cardId);

    /** Các chuyến đi đứng sau một dòng {@link #countRides}; {@code end} không bao gồm. */
    List<TripEntity> findByRouteIdAndBoardTimeGreaterThanEqualAndBoardTimeLessThan(int routeId, LocalDateTime start,
                                                                                LocalDateTime end);

    /** {@code end} không bao gồm. */
    @Query("""
            select cast(t.boardTime as LocalDate) as day, t.routeId as route, count(t) as rides,
                   sum(case when t.passUsed = true then 1L else 0L end) as passRides
            from TripEntity t where t.boardTime >= :start and t.boardTime < :end
            group by cast(t.boardTime as LocalDate), t.routeId""")
    List<RideCount> countRides(LocalDateTime start, LocalDateTime end);
}
