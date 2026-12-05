package com.buscard.backend.api;

import com.buscard.backend.domain.BlacklistEntity;
import com.buscard.backend.domain.BusRouteEntity;
import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.CardStatus;
import com.buscard.backend.domain.PassengerEntity;
import com.buscard.backend.domain.TransactionEntity;
import com.buscard.backend.repo.BlacklistRepository;
import com.buscard.backend.repo.BusRouteRepository;
import com.buscard.backend.security.CurrentUser;
import com.buscard.backend.service.CardService;
import com.buscard.backend.service.PortalService;
import com.buscard.backend.service.RouteCodes;
import com.buscard.backend.service.RouteHistoryService;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.TxType;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Cổng hành khách (chỉ PASSENGER): thẻ, lịch sử giao dịch và chuyến đi của chính mình, tự báo mất. */
@RestController
@RequestMapping("/api/portal")
public class PortalController {

    private final PortalService portal;
    private final CardService cardService;
    private final BlacklistRepository blacklist;
    private final BusRouteRepository routes;
    private final RouteHistoryService routeHistory;
    private final Clock clock;

    public PortalController(PortalService portal, CardService cardService, BlacklistRepository blacklist,
                            BusRouteRepository routes, RouteHistoryService routeHistory, Clock clock) {
        this.clock = clock;
        this.portal = portal;
        this.cardService = cardService;
        this.blacklist = blacklist;
        this.routes = routes;
        this.routeHistory = routeHistory;
    }

    public record PortalCard(String cardId, CardStatus status, String statusReason, Category category,
                             LocalDate cardExpiry, long balance, boolean lowBalance, LocalDateTime balanceAsOf,
                             PassType passType, int passRoute, String passRouteCode, LocalDate passExpiry,
                             boolean passActive, String replacedBy, boolean canReportLost) {
    }

    public record PortalMe(String username, String fullName, Long passengerId, Category category,
                           List<PortalCard> cards) {
    }

    public record PortalTx(long txCounter, TxType txType, long amount, long balanceAfter, int routeId,
                           String routeCode, int stationId, String stationName, LocalDateTime txTime) {
    }

    public record ReportLostRequest(@NotNull @Size(max = 200) String password, @Size(max = 150) String reason) {

        @Override
        public String toString() {
            return "ReportLostRequest[" + reason + "]";
        }
    }

    @GetMapping("/me")
    public PortalMe me() {
        PassengerEntity p = portal.passenger();
        RouteCodes codes = routeHistory.codes();
        List<PortalCard> cards = portal.cards().stream().map(c -> toCard(c, codes)).toList();
        return new PortalMe(CurrentUser.get().username(), p.getFullName(), p.getId(), p.getCategory(), cards);
    }

    @GetMapping("/cards/{cardId}/transactions")
    public Page<PortalTx> transactions(@PathVariable String cardId,
                                       @RequestParam(required = false) LocalDate from,
                                       @RequestParam(required = false) LocalDate to,
                                       @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "50") int size) {
        Map<Integer, BusRouteEntity> byId = routesById();
        RouteCodes codes = routeHistory.codes();
        return Page.of(portal.transactions(cardId, from, to, page, size), t -> toTx(t, byId, codes));
    }

    @GetMapping("/trips")
    public Page<TripController.TripDto> trips(@RequestParam(required = false) String cardId,
                                              @RequestParam(required = false) LocalDate from,
                                              @RequestParam(required = false) LocalDate to,
                                              @RequestParam(defaultValue = "0") int page,
                                              @RequestParam(defaultValue = "50") int size) {
        Map<Integer, BusRouteEntity> byId = routesById();
        RouteCodes codes = routeHistory.codes();
        return Page.of(portal.trips(cardId, from, to, page, size), t -> TripController.toDto(t,
                byId.get(t.getRouteId()), codes.at(t.getRouteId(), t.getBoardTime())));
    }

    @PostMapping("/cards/{cardId}/report-lost")
    public PortalCard reportLost(@PathVariable String cardId, @Validated @RequestBody ReportLostRequest req) {
        return toCard(portal.reportLost(cardId, req.password(), req.reason()), routeHistory.codes());
    }

    private PortalCard toCard(CardEntity c, RouteCodes codes) {
        CardStatus status = cardService.statusOf(c);
        BlacklistEntity entry = blacklist.findById(c.getCardId()).orElse(null);
        // lý do trong danh sách đen là thông tin đối soát nội bộ: hành khách chỉ được báo chung
        String reason = status == CardStatus.ACTIVE && entry != null
                ? "Thẻ đang bị chặn, vui lòng liên hệ quầy" : cardService.statusReason(c, entry);
        LocalDateTime asOf = portal.lastRecord(c.getCardId()).map(TransactionEntity::getTxTime).orElse(null);
        boolean passActive = c.getPassType() != PassType.NONE && c.getPassExpiry() != null
                && !c.getPassExpiry().isBefore(LocalDate.now(clock));
        String passRouteCode = c.getPassType() == PassType.SINGLE_ROUTE
                ? codes.at(c.getPassRoute(), LocalDateTime.now(clock)) : null;
        boolean canReportLost = status != CardStatus.LOST && status != CardStatus.REVOKED
                && status != CardStatus.REPLACED;
        return new PortalCard(c.getCardId(), status, reason, c.getCategory(), c.getCardExpiry(), c.getBalance(),
                c.getBalance() < PortalService.LOW_BALANCE, asOf, c.getPassType(), c.getPassRoute(), passRouteCode,
                c.getPassExpiry(), passActive, c.getReplacedBy(), canReportLost);
    }

    private static PortalTx toTx(TransactionEntity t, Map<Integer, BusRouteEntity> byId, RouteCodes codes) {
        boolean onRoute = t.getRouteId() != 0;
        return new PortalTx(t.getTxCounter(), t.getTxType(), t.getAmount(), t.getBalanceAfter(), t.getRouteId(),
                onRoute ? codes.at(t.getRouteId(), t.getTxTime()) : null, t.getStationId(),
                onRoute ? TripController.stationName(byId.get(t.getRouteId()), t.getStationId()) : null,
                t.getTxTime());
    }

    private Map<Integer, BusRouteEntity> routesById() {
        return routes.findAllByOrderByRouteIdAsc().stream()
                .collect(Collectors.toMap(BusRouteEntity::getRouteId, Function.identity()));
    }
}
