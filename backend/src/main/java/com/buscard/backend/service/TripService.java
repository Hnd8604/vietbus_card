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
import java.util.HashMap;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Derives trips from a card's tap records, always replaying the whole card in counter order so that late or
 * out-of-order records end up with the same result as ordered ones.
 */
@Service
public class TripService {

    private final TripRepository trips;
    private final TransactionRepository transactions;
    private final RouteHistoryService history;
    private final CategoryHistoryService categories;
    private final UpgradeMarkers markers;
    private final EntityManager em;

    /**
     * What a tap record needs from the records before it to be priced: for a tap-in, the forgotten trip its
     * penalty belongs to; for a tap-out, where and when the trip began.
     */
    record TapContext(Integer forgottenRoute, Integer boardStation, LocalDateTime boardTime, Long sourceCounter,
                      boolean unknownStop) {
    }

    public TripService(TripRepository trips, TransactionRepository transactions, RouteHistoryService history,
                       CategoryHistoryService categories, UpgradeMarkers markers, EntityManager em) {
        this.trips = trips;
        this.transactions = transactions;
        this.history = history;
        this.categories = categories;
        this.markers = markers;
        this.em = em;
    }

    @Transactional(readOnly = true)
    public Page<TripEntity> search(String cardId, Integer routeId, LocalDate from, LocalDate to, int page, int size) {
        Specification<TripEntity> spec = Specs.between("boardTime", from, to);
        spec = spec.and(Specs.equal("cardId", cardId == null || cardId.isBlank() ? null : cardId))
                .and(Specs.equal("routeId", routeId));
        return trips.findAll(spec, Specs.page(page, size, Sort.by(Sort.Order.desc("boardTime"), Sort.Order.desc("id"))));
    }

    /** Rebuilds the trips of one card; the caller holds the card lock. Returns the context of each tap record. */
    @Transactional
    public Map<Long, TapContext> rebuild(CardEntity card) {
        return rebuild(card, history.book());
    }

    /**
     * As {@link #rebuild(CardEntity)}, with the route history to judge by. A tap at a stop the route did not have
     * around that time (records subject to fare checks only) neither opens nor closes a distance trip; its penalty
     * still settles the open trip like any other tap-in.
     */
    @Transactional
    Map<Long, TapContext> rebuild(CardEntity card, RouteBook book) {
        Map<Long, TapContext> contexts = new HashMap<>();
        // null while the application starts: only records from before this start exist, and none of them is checked
        Instant checksSince = markers.since(UpgradeMarkers.FARE_CHECKS);
        Map<Long, TripEntity> stale = new HashMap<>();
        trips.findByCardId(card.getCardId()).forEach(t -> stale.put(t.getId(), t));

        TripEntity open = null;
        long openCounter = 0;
        TransactionEntity unknownBoarding = null;
        for (TransactionEntity tx : transactions.findByCardIdOrderByTxCounterAsc(card.getCardId())) {
            RouteConfig route = book.at(tx.getRouteId(), tx.getTxTime());
            boolean checked = checksSince != null && !tx.getRecordedAt().isBefore(checksSince);
            if (tx.getTxType() == TxType.BUY_PASS || tx.getTxType() == TxType.TOP_UP) {
                setParts(tx, 0, 0, null, null);
            } else if (tx.getTxType() == TxType.TAP_IN) {
                boolean unknown = checked && !book.knownStop(tx.getRouteId(), tx.getStationId(), tx.getTxTime());
                contexts.put(tx.getId(), new TapContext(open == null ? null : open.getRouteId(), null, null,
                        open == null ? null : openCounter, unknown));
                split(tx, route, open, card, book);
                // PASS_USED describes this ride only. A record from an older applet could also carry it for a
                // forgotten trip covered by the pass; a ride that paid a fare was certainly not covered.
                boolean passUsed = flag(tx, CardConstants.FLAG_PASS_USED) && tx.getFarePart() == 0;
                if (open != null) {
                    open.markUnclosed(tx.getPenaltyPart());
                }
                TripEntity trip = stale.remove(tx.getId());
                boolean isNew = trip == null;
                if (isNew) {
                    trip = new TripEntity(tx.getId(), card.getCardId());
                }
                boolean distance = route != null && route.distance() && !unknown;
                trip.board(tx.getRouteId(), tx.getStationId(), tx.getTxTime(), tx.getFarePart(), passUsed,
                        distance ? TripStatus.OPEN : TripStatus.COMPLETED);
                if (isNew) {
                    em.persist(trip);
                }
                open = distance ? trip : null;
                openCounter = tx.getTxCounter();
                unknownBoarding = unknown ? tx : null;
            } else {
                // A tap-out whose tap-in has not arrived yet still counts as revenue; the trip appears later.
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
                        || !book.knownStop(tx.getRouteId(), tx.getStationId(), tx.getTxTime())
                        || board != null && !book.knownStop(tx.getRouteId(), board, tx.getTxTime()));
                contexts.put(tx.getId(), new TapContext(null, board, boardTime, source, unknown));
                if (sameRoute && !unknown) {
                    open.alight(tx.getStationId(), tx.getTxTime(),
                            stops(route, open.getBoardStation(), tx.getStationId()), tx.getAmount(),
                            flag(tx, CardConstants.FLAG_PASS_USED));
                    open = null;
                }
                unknownBoarding = null;
            }
        }
        trips.deleteAll(stale.values());
        return contexts;
    }

    /** The record holds one combined amount: separate the new trip's fare from the forgotten trip's penalty. */
    private void split(TransactionEntity tx, RouteConfig route, TripEntity open, CardEntity card, RouteBook book) {
        if (!flag(tx, CardConstants.FLAG_PENALTY)) {
            setParts(tx, tx.getAmount(), 0, null, null);
            return;
        }
        Long penalised = open == null ? null : open.getId();
        if (tx.getFarePart() != null && penalised != null && penalised.equals(tx.getPenaltyTripId())) {
            return; // keep the original split even if fares were edited since
        }
        boolean flat = route == null || !route.distance();
        Category category = categories.at(card, tx.getTxTime());
        boolean newTripFree = !flat || flag(tx, CardConstants.FLAG_PASS_USED);
        RouteConfig openRoute = open == null ? null : book.at(open.getRouteId(), tx.getTxTime());
        long penalty;
        if (newTripFree) {
            penalty = tx.getAmount();
        } else if (openRoute != null) {
            penalty = FareService.penalty(openRoute, category);
        } else if (route != null) {
            penalty = tx.getAmount() - FareService.rideFare(route, category, null, null);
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
