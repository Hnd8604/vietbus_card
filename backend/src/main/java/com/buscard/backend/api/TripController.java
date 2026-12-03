package com.buscard.backend.api;

import com.buscard.backend.domain.BusRouteEntity;
import com.buscard.backend.domain.Role;
import com.buscard.backend.domain.RouteStationEntity;
import com.buscard.backend.domain.TripEntity;
import com.buscard.backend.domain.TripStatus;
import com.buscard.backend.repo.BusRouteRepository;
import com.buscard.backend.security.CurrentUser;
import com.buscard.backend.service.ApiException;
import com.buscard.backend.service.CardAuthService;
import com.buscard.backend.service.RouteCodes;
import com.buscard.backend.service.RouteHistoryService;
import com.buscard.backend.service.TripService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TripController {

    private final TripService trips;
    private final BusRouteRepository routes;
    private final CardAuthService cardAuth;
    private final RouteHistoryService routeHistory;

    public TripController(TripService trips, BusRouteRepository routes, CardAuthService cardAuth,
                          RouteHistoryService routeHistory) {
        this.trips = trips;
        this.routes = routes;
        this.cardAuth = cardAuth;
        this.routeHistory = routeHistory;
    }

    public record TripDto(Long id, String cardId, int routeId, String routeCode, int boardStation,
                          String boardStationName, LocalDateTime boardTime, Integer alightStation,
                          String alightStationName, LocalDateTime alightTime, Integer stops, long fare, long penalty,
                          boolean passUsed, TripStatus status) {
    }

    @GetMapping("/api/trips")
    public Page<TripDto> list(@RequestParam(required = false) String cardId,
                              @RequestParam(required = false) Integer routeId,
                              @RequestParam(required = false) LocalDate from,
                              @RequestParam(required = false) LocalDate to,
                              @RequestParam(defaultValue = "0") int page,
                              @RequestParam(defaultValue = "50") int size) {
        if (!CurrentUser.get().is(Role.ADMIN) && (cardId == null || cardId.isBlank())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Máy bán vé chỉ xem được chuyến của một thẻ (cardId)");
        }
        if (cardId != null && !cardId.isBlank()) {
            cardAuth.requireCard(cardId);
        }
        Map<Integer, BusRouteEntity> byId = routes.findAllByOrderByRouteIdAsc().stream()
                .collect(Collectors.toMap(BusRouteEntity::getRouteId, Function.identity()));
        RouteCodes codes = routeHistory.codes();
        return Page.of(trips.search(cardId, routeId, from, to, page, size),
                t -> toDto(t, byId.get(t.getRouteId()), codes.at(t.getRouteId(), t.getBoardTime())));
    }

    /** The code is the one in force at boarding, also for a deleted or re-created route. */
    private static TripDto toDto(TripEntity t, BusRouteEntity route, String code) {
        return new TripDto(t.getId(), t.getCardId(), t.getRouteId(), code,
                t.getBoardStation(), stationName(route, t.getBoardStation()), t.getBoardTime(),
                t.getAlightStation(), stationName(route, t.getAlightStation()), t.getAlightTime(),
                t.getStops(), t.getFare(), t.getPenalty(), t.isPassUsed(), t.getStatus());
    }

    private static String stationName(BusRouteEntity route, Integer stationId) {
        return route == null || stationId == null ? null : route.getStations().stream()
                .filter(s -> s.getStationId() == stationId)
                .map(RouteStationEntity::getName)
                .findFirst().orElse(null);
    }
}
