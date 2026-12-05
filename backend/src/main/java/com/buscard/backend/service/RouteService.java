package com.buscard.backend.service;

import com.buscard.backend.domain.BusRouteEntity;
import com.buscard.backend.domain.RouteStationEntity;
import com.buscard.backend.repo.BusRouteRepository;
import com.buscard.backend.repo.CardRepository;
import com.buscard.backend.repo.TransactionRepository;
import com.buscard.backend.repo.UserRepository;
import com.buscard.common.CardConstants.RouteMode;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Quản trị tuyến, trạm và giá vé. */
@Service
public class RouteService {

    public record Station(int stationId, int sequenceOrder, String name) {
    }

    public record RouteSpec(String code, String name, RouteMode mode, long baseFare, long farePerStation,
                            long maxFare, long monthlyPassPrice, List<Station> stations) {
    }

    private final BusRouteRepository routes;
    private final TransactionRepository transactions;
    private final CardRepository cards;
    private final AuditService audit;
    private final RouteHistoryService history;
    private final UserRepository users;

    public RouteService(BusRouteRepository routes, TransactionRepository transactions, CardRepository cards,
                        AuditService audit, RouteHistoryService history, UserRepository users) {
        this.users = users;
        this.routes = routes;
        this.transactions = transactions;
        this.cards = cards;
        this.audit = audit;
        this.history = history;
    }

    public BusRouteEntity create(int routeId, RouteSpec spec) {
        return audit.audited("ROUTE_CREATE", String.valueOf(routeId), describe(spec), () -> {
            validate(routeId, spec);
            if (routes.existsById(routeId)) {
                throw new ApiException(HttpStatus.CONFLICT, "Mã tuyến đã tồn tại: " + routeId);
            }
            BusRouteEntity route = new BusRouteEntity(routeId, spec.code(), spec.name(), spec.mode(), spec.baseFare(),
                    spec.farePerStation(), spec.maxFare(), spec.monthlyPassPrice());
            spec.stations().forEach(s -> route.addStation(s.stationId(), s.sequenceOrder(), s.name()));
            BusRouteEntity saved = routes.save(route);
            history.recordCurrent(saved);
            return saved;
        });
    }

    public BusRouteEntity update(int routeId, RouteSpec spec) {
        return audit.audited("ROUTE_UPDATE", String.valueOf(routeId), describe(spec), () -> {
            validate(routeId, spec);
            BusRouteEntity route = find(routeId);
            if (transactions.existsByRouteId(routeId)) {
                checkHistoryStaysValid(route, spec);
            }
            history.ensureHistory(route);
            route.update(spec.code(), spec.name(), spec.mode(), spec.baseFare(), spec.farePerStation(), spec.maxFare(),
                    spec.monthlyPassPrice(), spec.stations().stream()
                            .map(s -> new RouteStationEntity(route, s.stationId(), s.sequenceOrder(), s.name())).toList());
            BusRouteEntity saved = routes.save(route);
            history.recordCurrent(saved);
            return saved;
        });
    }

    public void delete(int routeId) {
        audit.audited("ROUTE_DELETE", String.valueOf(routeId), (String) null, () -> {
            BusRouteEntity route = find(routeId);
            if (transactions.existsByRouteId(routeId)) {
                throw new ApiException(HttpStatus.CONFLICT, "Tuyến đã có giao dịch, không thể xóa");
            }
            if (cards.existsByPassRoute(routeId) || cards.existsByTransferPassRoute(routeId)) {
                throw new ApiException(HttpStatus.CONFLICT, "Tuyến đang có vé tháng, không thể xóa");
            }
            if (users.existsByRouteId(routeId)) {
                throw new ApiException(HttpStatus.CONFLICT, "Tuyến đang được gán cho tài khoản máy quẹt, không thể xóa");
            }
            history.ensureHistory(route);
            history.recordDeleted(routeId);
            routes.delete(route);
            return routeId;
        });
    }

    /** Chuyến đi được dựng lại từ bản ghi, nên tuyến đã dùng giữ nguyên cách tính tiền và các trạm đã có người quẹt. */
    private void checkHistoryStaysValid(BusRouteEntity route, RouteSpec spec) {
        if (route.getMode() != spec.mode()) {
            throw new ApiException(HttpStatus.CONFLICT, "Tuyến đã có giao dịch, không thể đổi cách tính giá");
        }
        Set<Integer> kept = spec.stations().stream().map(Station::stationId).collect(Collectors.toSet());
        for (RouteStationEntity s : route.getStations()) {
            if (!kept.contains(s.getStationId())
                    && transactions.existsByRouteIdAndStationId(route.getRouteId(), s.getStationId())) {
                throw new ApiException(HttpStatus.CONFLICT, "Trạm đã có giao dịch, không thể xóa: " + s.getName());
            }
        }
    }

    private void validate(int routeId, RouteSpec spec) {
        if (spec.maxFare() < spec.baseFare()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "maxFare: phải lớn hơn hoặc bằng baseFare");
        }
        Set<Integer> ids = new HashSet<>();
        Set<Integer> orders = new HashSet<>();
        for (Station s : spec.stations()) {
            if (!ids.add(s.stationId()) || !orders.add(s.sequenceOrder())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "stations: trùng mã trạm hoặc thứ tự");
            }
        }
        if (routes.existsByCodeAndRouteIdNot(spec.code(), routeId)) {
            throw new ApiException(HttpStatus.CONFLICT, "Số hiệu tuyến đã tồn tại: " + spec.code());
        }
    }

    private BusRouteEntity find(int routeId) {
        return routes.findWithStationsByRouteId(routeId).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy tuyến: " + routeId));
    }

    private static String describe(RouteSpec s) {
        return s.code() + " " + s.mode() + ", giá " + s.baseFare() + "/" + s.farePerStation() + "/" + s.maxFare()
                + ", vé tháng " + s.monthlyPassPrice() + ", " + s.stations().size() + " trạm";
    }
}
