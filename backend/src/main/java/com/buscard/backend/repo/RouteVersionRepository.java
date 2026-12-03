package com.buscard.backend.repo;

import com.buscard.backend.domain.RouteVersionEntity;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RouteVersionRepository extends JpaRepository<RouteVersionEntity, Long> {

    List<RouteVersionEntity> findAllByOrderByRouteIdAscIdAsc();

    boolean existsByRouteId(int routeId);

    Optional<RouteVersionEntity> findFirstByRouteIdOrderByIdDesc(int routeId);
}
