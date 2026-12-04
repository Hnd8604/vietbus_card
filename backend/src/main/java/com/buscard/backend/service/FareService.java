package com.buscard.backend.service;

import com.buscard.backend.domain.BusRouteEntity;
import com.buscard.backend.repo.BusRouteRepository;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.RouteMode;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Tính giá vé lượt, tiền phạt và giá vé tháng theo tuyến và đối tượng hành khách. */
@Service
// Chỉ đọc, để tuyến không tồn tại không làm hỏng giao dịch của bên gọi (xem TransactionService.price).
@Transactional(readOnly = true, noRollbackFor = ApiException.class)
public class FareService {

    public static final long INTERLINE_MONTHLY_PRICE = 280_000L;

    private final BusRouteRepository routeRepository;

    public FareService(BusRouteRepository routeRepository) {
        this.routeRepository = routeRepository;
    }

    public record FareQuote(int routeId, RouteMode mode, Category category,
                            long fare, long minBoardBalance, long penalty) {
    }

    public FareQuote quoteTrip(int routeId, Category category, Integer fromStationId, Integer toStationId) {
        BusRouteEntity route = routeRepository.findWithStationsByRouteId(routeId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy tuyến: " + routeId));
        RouteConfig config = RouteConfig.of(route);
        long penalty = penalty(config, category);
        long minBoard = rideFare(config, category, null, null);
        long fare = config.distance() ? rideFare(config, category, fromStationId, toStationId) : minBoard;
        return new FareQuote(routeId, config.mode(), category, fare, minBoard, penalty);
    }

    /**
     * Giá vé lượt trên {@code route}: giá đồng hạng, hoặc với tuyến theo chặng là giá giữa hai trạm
     * (giá lên xe khi không biết một trong hai trạm).
     *
     * @throws ApiException 400 nếu một trạm đã cho không nằm trên tuyến theo chặng
     */
    static long rideFare(RouteConfig route, Category category, Integer fromStationId, Integer toStationId) {
        int percent = singleRidePercent(category);
        if (!route.distance() || fromStationId == null || toStationId == null) {
            return applyPercent(route.baseFare(), percent);
        }
        int stops = Math.abs(sequence(route, toStationId) - sequence(route, fromStationId));
        long rawFare = Math.min(route.maxFare(), route.baseFare() + stops * route.farePerStation());
        return applyPercent(rawFare, percent);
    }

    /** Mức phí khi quên quẹt xuống trên {@code route}. */
    static long penalty(RouteConfig route, Category category) {
        return applyPercent(route.maxFare(), singleRidePercent(category));
    }

    public long quoteMonthlyPass(PassType type, Integer routeId, Category category) {
        if (type == PassType.NONE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Loại vé tháng phải là SINGLE_ROUTE hoặc INTERLINE");
        }
        long base;
        if (type == PassType.INTERLINE) {
            base = INTERLINE_MONTHLY_PRICE;
        } else {
            if (routeId == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Vé một tuyến cần routeId");
            }
            BusRouteEntity route = routeRepository.findById(routeId)
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy tuyến: " + routeId));
            base = route.getMonthlyPassPrice();
        }
        int percent = category == Category.NORMAL ? 100 : 50;
        return applyPercent(base, percent);
    }

    private static int singleRidePercent(Category category) {
        return switch (category) {
            case NORMAL -> 100;
            case STUDENT -> 50;
            case ELDERLY, DISABLED -> 0;
        };
    }

    private static long applyPercent(long amount, int percent) {
        return (amount * percent) / 100;
    }

    private static int sequence(RouteConfig route, int stationId) {
        Integer seq = route.sequenceByStation().get(stationId);
        if (seq == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "Trạm " + stationId + " không thuộc tuyến " + route.routeId());
        }
        return seq;
    }
}
