package com.buscard.backend.service;

import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.TransactionEntity;
import com.buscard.backend.domain.TripEntity;
import com.buscard.backend.domain.TripStatus;
import com.buscard.backend.repo.TransactionRepository;
import com.buscard.backend.repo.TripRepository;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.TxType;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Suy ra chuyến đi từ các bản ghi quẹt của thẻ, luôn phát lại toàn bộ thẻ theo thứ tự bộ đếm để
 * bản ghi đến muộn hoặc sai thứ tự cho cùng kết quả như bản ghi đúng thứ tự.
 */
@Service
public class TripService {

    private final TripRepository trips;
    private final TransactionRepository transactions;
    private final RouteHistoryService history;
    private final CategoryHistoryService categories;
    private final UpgradeMarkers markers;
    private final EntityManager em;
    private final Clock clock;

    /**
     * Những gì một bản ghi quẹt cần từ các bản ghi trước nó để tính giá: với quẹt lên, chuyến quên quẹt mà
     * tiền phạt thuộc về; với quẹt xuống, chuyến bắt đầu ở đâu và khi nào.
     */
    record TapContext(Integer forgottenRoute, Integer boardStation, LocalDateTime boardTime, Long sourceCounter,
                      boolean unknownStop) {
    }

    public TripService(TripRepository trips, TransactionRepository transactions, RouteHistoryService history,
                       CategoryHistoryService categories, UpgradeMarkers markers, EntityManager em,
                       Clock clock) {
        this.trips = trips;
        this.transactions = transactions;
        this.history = history;
        this.categories = categories;
        this.markers = markers;
        this.em = em;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Page<TripEntity> search(String cardId, Integer routeId, LocalDate from, LocalDate to, int page, int size) {
        Specification<TripEntity> spec = Specs.between("boardTime", from, to);
        spec = spec.and(Specs.equal("cardId", cardId == null || cardId.isBlank() ? null : cardId))
                .and(Specs.equal("routeId", routeId));
        return trips.findAll(spec, Specs.page(page, size, Sort.by(Sort.Order.desc("boardTime"), Sort.Order.desc("id"))));
    }

    /** Chuyến của một nhóm thẻ (các thẻ của một hành khách). */
    @Transactional(readOnly = true)
    public Page<TripEntity> searchCards(Collection<String> cardIds, LocalDate from, LocalDate to, int page, int size) {
        Specification<TripEntity> spec = Specs.<TripEntity>between("boardTime", from, to)
                .and((root, cq, cb) -> cardIds.isEmpty() ? cb.disjunction() : root.get("cardId").in(cardIds));
        return trips.findAll(spec, Specs.page(page, size, Sort.by(Sort.Order.desc("boardTime"), Sort.Order.desc("id"))));
    }

    /** Dựng lại các chuyến đi của một thẻ; bên gọi giữ khóa thẻ. Trả về ngữ cảnh của mỗi bản ghi quẹt. */
    @Transactional
    public Map<Long, TapContext> rebuild(CardEntity card) {
        return rebuild(card, history.book());
    }

    /**
     * Như {@link #rebuild(CardEntity)}, kèm lịch sử tuyến để xét. Lần quẹt tại trạm mà tuyến không có
     * quanh thời điểm đó (chỉ với bản ghi thuộc diện kiểm tra giá vé) không mở cũng không đóng chuyến theo chặng; tiền phạt của nó
     * vẫn tất toán chuyến đang mở như mọi lần quẹt lên khác. Cấu hình và đối tượng được lấy quanh thời điểm
     * đối soát của mỗi bản ghi ({@link ReconTime}); chuyến đi giữ thời gian ghi trong bản ghi.
     */
    @Transactional
    Map<Long, TapContext> rebuild(CardEntity card, RouteBook book) {
        Map<Long, TapContext> contexts = new HashMap<>();
        // null khi ứng dụng đang khởi động: chỉ có các bản ghi từ trước lần khởi động này, và không bản ghi nào được kiểm tra
        Instant checksSince = markers.since(UpgradeMarkers.FARE_CHECKS);
        Map<Long, TripEntity> stale = new HashMap<>();
        trips.findByCardId(card.getCardId()).forEach(t -> stale.put(t.getId(), t));

        List<TransactionEntity> records = transactions.findByCardIdOrderByTxCounterAsc(card.getCardId());
        Map<Long, LocalDateTime> recon = ReconTime.byCounter(records, clock.getZone());
        TripEntity open = null;
        RouteConfig openVersion = null;
        long openCounter = 0;
        TransactionEntity unknownBoarding = null;
        for (TransactionEntity tx : records) {
            LocalDateTime at = recon.get(tx.getTxCounter());
            boolean checked = checksSince != null && !tx.getRecordedAt().isBefore(checksSince);
            if (tx.getTxType() == TxType.BUY_PASS || tx.getTxType() == TxType.TOP_UP) {
                setParts(tx, 0, 0, null, null);
            } else if (tx.getTxType() == TxType.TAP_IN) {
                boolean unknown = checked && !book.knownStop(tx.getRouteId(), tx.getStationId(), at);
                contexts.put(tx.getId(), new TapContext(open == null ? null : open.getRouteId(), null, null,
                        open == null ? null : openCounter, unknown));
                Boarding boarding = boarding(tx, open, openVersion, card, book, at);
                split(tx, boarding, open, openVersion, card, book, at);
                // PASS_USED chỉ mô tả chuyến đi này. Bản ghi từ applet cũ hơn cũng có thể mang cờ này cho một
                // chuyến quên quẹt được vé tháng bao phủ; chuyến đi đã trả tiền vé chắc chắn không được bao phủ.
                boolean passUsed = flag(tx, CardConstants.FLAG_PASS_USED) && tx.getFarePart() == 0;
                if (open != null) {
                    open.markUnclosed(tx.getPenaltyPart());
                }
                TripEntity trip = stale.remove(tx.getId());
                boolean isNew = trip == null;
                if (isNew) {
                    trip = new TripEntity(tx.getId(), card.getCardId());
                }
                boolean distance = boarding.distance() && !unknown;
                trip.board(tx.getRouteId(), tx.getStationId(), tx.getTxTime(), tx.getFarePart(), passUsed,
                        distance ? TripStatus.OPEN : TripStatus.COMPLETED);
                if (isNew) {
                    em.persist(trip);
                }
                open = distance ? trip : null;
                openVersion = distance ? boarding.version() : null;
                openCounter = tx.getTxCounter();
                unknownBoarding = unknown ? tx : null;
            } else {
                // Lần quẹt xuống mà lần quẹt lên chưa đến vẫn được tính là doanh thu; chuyến đi xuất hiện sau.
                setParts(tx, tx.getAmount(), 0, null, null);
                boolean sameRoute = open != null && open.getRouteId() == tx.getRouteId();
                boolean afterUnknown = !sameRoute && unknownBoarding != null
                        && unknownBoarding.getRouteId() == tx.getRouteId();
                Integer board = sameRoute ? Integer.valueOf(open.getBoardStation())
                        : afterUnknown ? Integer.valueOf(unknownBoarding.getStationId()) : null;
                LocalDateTime boardTime = sameRoute ? open.getBoardTime()
                        : afterUnknown ? unknownBoarding.getTxTime() : null;
                Long source = sameRoute ? Long.valueOf(openCounter)
                        : afterUnknown ? unknownBoarding.getTxCounter() : null;
                boolean unknown = checked && (afterUnknown
                        || !book.knownStop(tx.getRouteId(), tx.getStationId(), at)
                        || board != null && !book.knownStop(tx.getRouteId(), board, at));
                contexts.put(tx.getId(), new TapContext(null, board, boardTime, source, unknown));
                if (sameRoute && !unknown) {
                    int from = open.getBoardStation();
                    int to = tx.getStationId();
                    RouteConfig both = book.latest(tx.getRouteId(), at, r -> r.hasStation(from) && r.hasStation(to));
                    open.alight(to, tx.getTxTime(), stops(both, from, to), tx.getAmount(),
                            flag(tx, CardConstants.FLAG_PASS_USED));
                    open = null;
                    openVersion = null;
                }
                unknownBoarding = null;
            }
        }
        trips.deleteAll(stale.values());
        return contexts;
    }

    /**
     * Cách đọc một lần quẹt lên: cấu hình chuyến đi của nó theo, có mở chuyến theo chặng hay không, và phần tiền phạt
     * khi điều đó đã được quyết định giữa chừng (null: quyết định trong {@link #split}).
     */
    private record Boarding(RouteConfig version, boolean distance, Long penalty) {
    }

    /**
     * Loại chuyến đi mà một lần quẹt lên bắt đầu. Trên tuyến vừa đồng hạng vừa theo chặng quanh thời điểm đối soát,
     * máy có thể đã chạy theo bảng nào cũng được: chuyến là đồng hạng nếu số tiền (trừ tiền phạt) là giá đồng hạng lớn hơn 0,
     * là lên xe theo chặng nếu bằng 0 và không dùng vé tháng, còn lại thì theo cấu hình lúc đó.
     */
    private Boarding boarding(TransactionEntity tx, TripEntity open, RouteConfig openVersion, CardEntity card,
                              RouteBook book, LocalDateTime at) {
        RouteConfig current = book.at(tx.getRouteId(), at);
        Boarding configured = new Boarding(current, current != null && current.distance(), null);
        List<RouteConfig> around = book.around(tx.getRouteId(), at);
        boolean mixed = around.stream().anyMatch(RouteConfig::distance)
                && around.stream().anyMatch(r -> !r.distance());
        if (!mixed) {
            return configured;
        }
        Set<Category> lately = categories.within(card, at.minus(RouteBook.LOOKBACK), at.plus(RouteBook.LOOKAHEAD));
        boolean penaltyFlag = flag(tx, CardConstants.FLAG_PENALTY);
        List<Long> penalties = penaltyFlag && open != null
                ? penalties(open, openVersion, card, book, at, lately) : List.of(0L);
        for (long penalty : penalties) {
            long fare = tx.getAmount() - penalty;
            for (RouteConfig r : around) {
                if (fare > 0 && !r.distance() && fares(r, lately).contains(fare)) {
                    return new Boarding(r, false, penaltyFlag ? penalty : null);
                }
            }
        }
        if (!flag(tx, CardConstants.FLAG_PASS_USED) && penalties.contains(tx.getAmount())) {
            return new Boarding(book.latest(tx.getRouteId(), at, RouteConfig::distance), true,
                    penaltyFlag ? tx.getAmount() : null);
        }
        return configured;
    }

    /**
     * Các mức phạt mà chuyến quên quẹt có thể đã bị tính, khả năng cao nhất trước: giá tối đa của
     * cấu hình lúc mở chuyến, rồi của mọi cấu hình của tuyến quanh thời điểm đó.
     */
    private List<Long> penalties(TripEntity open, RouteConfig openVersion, CardEntity card, RouteBook book,
                                 LocalDateTime at, Set<Category> lately) {
        Set<Long> result = new LinkedHashSet<>();
        RouteConfig likeliest = openVersion != null ? openVersion : book.at(open.getRouteId(), at);
        if (likeliest != null) {
            result.add(FareService.penalty(likeliest, categories.at(card, at)));
        }
        for (RouteConfig r : book.around(open.getRouteId(), at)) {
            for (Category c : lately) {
                result.add(FareService.penalty(r, c));
            }
        }
        return new ArrayList<>(result);
    }

    private static Set<Long> fares(RouteConfig route, Set<Category> categories) {
        Set<Long> result = new HashSet<>();
        categories.forEach(c -> result.add(FareService.rideFare(route, c, null, null)));
        return result;
    }

    /** Bản ghi chứa một số tiền gộp: tách giá vé chuyến mới khỏi tiền phạt chuyến quên quẹt. */
    private void split(TransactionEntity tx, Boarding boarding, TripEntity open, RouteConfig openVersion,
                       CardEntity card, RouteBook book, LocalDateTime at) {
        if (!flag(tx, CardConstants.FLAG_PENALTY)) {
            setParts(tx, tx.getAmount(), 0, null, null);
            return;
        }
        Long penalised = open == null ? null : open.getId();
        if (tx.getFarePart() != null && penalised != null && penalised.equals(tx.getPenaltyTripId())) {
            return; // giữ cách tách ban đầu kể cả khi giá vé đã bị sửa từ đó
        }
        RouteConfig route = boarding.version();
        long penalty;
        if (boarding.penalty() != null) {
            penalty = boarding.penalty();
        } else if (route != null && route.distance() || flag(tx, CardConstants.FLAG_PASS_USED)) {
            penalty = tx.getAmount(); // chuyến mới miễn phí lúc lên xe
        } else if (open != null) {
            // mức phạt khả năng cao nhất mà phần còn lại là giá vé của chuyến mới, nếu không thì lấy mức khả năng cao nhất
            Set<Category> lately = categories.within(card, at.minus(RouteBook.LOOKBACK),
                    at.plus(RouteBook.LOOKAHEAD));
            List<Long> candidates = penalties(open, openVersion, card, book, at, lately);
            Set<Long> rideFares = route == null ? Set.of() : fares(route, lately);
            penalty = candidates.stream().filter(p -> rideFares.contains(tx.getAmount() - p)).findFirst()
                    .orElse(candidates.isEmpty() ? 0L : candidates.get(0));
        } else if (route != null) {
            penalty = tx.getAmount() - FareService.rideFare(route, categories.at(card, at), null, null);
        } else {
            penalty = 0;
        }
        penalty = Math.max(0, Math.min(tx.getAmount(), penalty));
        setParts(tx, tx.getAmount() - penalty, penalty, open == null ? tx.getRouteId() : open.getRouteId(), penalised);
    }

    private static void setParts(TransactionEntity tx, long fare, long penalty, Integer penaltyRoute, Long penaltyTrip) {
        tx.setFarePart(fare);
        tx.setPenaltyPart(penalty);
        tx.setPenaltyRouteId(penaltyRoute);
        tx.setPenaltyTripId(penaltyTrip);
    }

    private static Integer stops(RouteConfig route, int from, int to) {
        Integer a = route == null ? null : route.sequenceByStation().get(from);
        Integer b = route == null ? null : route.sequenceByStation().get(to);
        return a == null || b == null ? null : Integer.valueOf(Math.abs(b - a));
    }

    private static boolean flag(TransactionEntity tx, int mask) {
        return (tx.getFlags() & mask) != 0;
    }
}
