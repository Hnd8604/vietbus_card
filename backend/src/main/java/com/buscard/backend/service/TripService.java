package com.buscard.backend.service;

import com.buscard.backend.domain.BusRouteEntity;
import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.RouteStationEntity;
import com.buscard.backend.domain.TransactionEntity;
import com.buscard.backend.domain.TripEntity;
import com.buscard.backend.domain.TripStatus;
import com.buscard.backend.repo.BusRouteRepository;
import com.buscard.backend.repo.TransactionRepository;
import com.buscard.backend.repo.TripRepository;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.RouteMode;
import com.buscard.common.CardConstants.TxType;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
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
    private final BusRouteRepository routes;
    private final FareService fares;
    private final CategoryHistoryService categories;
    private final EntityManager em;

    /**
     * What a tap record needs from the records before it to be priced: for a tap-in, the forgotten trip its
     * penalty belongs to; for a tap-out, where and when the trip began.
     */
    record TapContext(Integer forgottenRoute, Integer boardStation, LocalDateTime boardTime, Long sourceCounter) {
    }

    public TripService(TripRepository trips, TransactionRepository transactions, BusRouteRepository routes,
                       FareService fares, CategoryHistoryService categories, EntityManager em) {
        this.trips = trips;
        this.transactions = transactions;
        this.routes = routes;
        this.fares = fares;
        this.categories = categories;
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
        Map<Long, TapContext> contexts = new HashMap<>();
        Map<Integer, BusRouteEntity> routeById = routes.findAllByOrderByRouteIdAsc().stream()
                .collect(Collectors.toMap(BusRouteEntity::getRouteId, Function.identity()));
        Map<Long, TripEntity> stale = new HashMap<>();
        trips.findByCardId(card.getCardId()).forEach(t -> stale.put(t.getId(), t));

        TripEntity open = null;
        long openCounter = 0;
        for (TransactionEntity tx : transactions.findByCardIdOrderByTxCounterAsc(card.getCardId())) {
            BusRouteEntity route = routeById.get(tx.getRouteId());
            if (tx.getTxType() == TxType.BUY_PASS || tx.getTxType() == TxType.TOP_UP) {
                setParts(tx, 0, 0, null, null);
            } else if (tx.getTxType() == TxType.TAP_IN) {
                contexts.put(tx.getId(), new TapContext(open == null ? null : open.getRouteId(), null, null,
                        open == null ? null : openCounter));
                split(tx, route, open, card, routeById);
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
                boolean distance = route != null && route.getMode() == RouteMode.DISTANCE;
                trip.board(tx.getRouteId(), tx.getStationId(), tx.getTxTime(), tx.getFarePart(), passUsed,
                        distance ? TripStatus.OPEN : TripStatus.COMPLETED);
                if (isNew) {
                    em.persist(trip);
                }
                open = distance ? trip : null;
                openCounter = tx.getTxCounter();
            } else {
                // A tap-out whose tap-in has not arrived yet still counts as revenue; the trip appears later.
                setParts(tx, tx.getAmount(), 0, null, null);
                boolean closes = open != null && open.getRouteId() == tx.getRouteId();
                contexts.put(tx.getId(), new TapContext(null, closes ? open.getBoardStation() : null,
                        closes ? open.getBoardTime() : null, closes ? openCounter : null));
                if (closes) {
                    open.alight(tx.getStationId(), tx.getTxTime(),
                            stops(route, open.getBoardStation(), tx.getStationId()), tx.getAmount(),
                            flag(tx, CardConstants.FLAG_PASS_USED));
                    open = null;
                }
            }
        }
        trips.deleteAll(stale.values());
        return contexts;
    }

    /** The record holds one combined amount: separate the new trip's fare from the forgotten trip's penalty. */
    private void split(TransactionEntity tx, BusRouteEntity route, TripEntity open, CardEntity card,
                       Map<Integer, BusRouteEntity> routeById) {
        if (!flag(tx, CardConstants.FLAG_PENALTY)) {
            setParts(tx, tx.getAmount(), 0, null, null);
            return;
        }
        Long penalised = open == null ? null : open.getId();
        if (tx.getFarePart() != null && penalised != null && penalised.equals(tx.getPenaltyTripId())) {
            return; // keep the original split even if fares were edited since
        }
        boolean flat = route == null || route.getMode() == RouteMode.FLAT;
        Category category = categories.at(card, tx.getTxTime());
        boolean newTripFree = !flat || flag(tx, CardConstants.FLAG_PASS_USED);
        long penalty;
        if (newTripFree) {
            penalty = tx.getAmount();
        } else if (open != null && routeById.containsKey(open.getRouteId())) {
            penalty = fares.quoteTrip(open.getRouteId(), category, null, null).penalty();
        } else if (route != null) {
            penalty = tx.getAmount() - fares.quoteTrip(route.getRouteId(), category, null, null).fare();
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

    private static Integer stops(BusRouteEntity route, int from, int to) {
        Integer a = sequence(route, from);
        Integer b = sequence(route, to);
        return a == null || b == null ? null : Integer.valueOf(Math.abs(b - a));
    }

    private static Integer sequence(BusRouteEntity route, int stationId) {
        return route == null ? null : route.getStations().stream()
                .filter(s -> s.getStationId() == stationId)
                .map(RouteStationEntity::getSequenceOrder)
                .findFirst().orElse(null);
    }

    private static boolean flag(TransactionEntity tx, int mask) {
        return (tx.getFlags() & mask) != 0;
    }
}
