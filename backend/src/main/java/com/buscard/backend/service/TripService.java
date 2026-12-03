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
    private final Clock clock;

    /**
     * What a tap record needs from the records before it to be priced: for a tap-in, the forgotten trip its
     * penalty belongs to; for a tap-out, where and when the trip began.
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

    /** Rebuilds the trips of one card; the caller holds the card lock. Returns the context of each tap record. */
    @Transactional
    public Map<Long, TapContext> rebuild(CardEntity card) {
        return rebuild(card, history.book());
    }

    /**
     * As {@link #rebuild(CardEntity)}, with the route history to judge by. A tap at a stop the route did not have
     * around that time (records subject to fare checks only) neither opens nor closes a distance trip; its penalty
     * still settles the open trip like any other tap-in. Configurations and categories are taken around each record's
     * reconciliation time ({@link ReconTime}); trips keep the times in the records.
     */
    @Transactional
    Map<Long, TapContext> rebuild(CardEntity card, RouteBook book) {
        Map<Long, TapContext> contexts = new HashMap<>();
        // null while the application starts: only records from before this start exist, and none of them is checked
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
     * How a tap-in is read: the configuration its trip follows, whether it opens a distance trip, and the penalty
     * part when that was decided along the way (null: decide in {@link #split}).
     */
    private record Boarding(RouteConfig version, boolean distance, Long penalty) {
    }

    /**
     * The kind of trip a tap-in starts. On a route that was both flat and distance around the reconciliation time, a
     * terminal may have run on either table: the ride is flat if the amount (less a penalty) is a flat fare above 0,
     * a distance boarding if it is 0 and no pass was used, and otherwise as configured at that time.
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
     * The penalties a forgotten trip may have been charged, the likeliest first: the maximum fare of the
     * configuration it was opened under, then of every configuration of its route around the time.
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

    /** The record holds one combined amount: separate the new trip's fare from the forgotten trip's penalty. */
    private void split(TransactionEntity tx, Boarding boarding, TripEntity open, RouteConfig openVersion,
                       CardEntity card, RouteBook book, LocalDateTime at) {
        if (!flag(tx, CardConstants.FLAG_PENALTY)) {
            setParts(tx, tx.getAmount(), 0, null, null);
            return;
        }
        Long penalised = open == null ? null : open.getId();
        if (tx.getFarePart() != null && penalised != null && penalised.equals(tx.getPenaltyTripId())) {
            return; // keep the original split even if fares were edited since
        }
        RouteConfig route = boarding.version();
        long penalty;
        if (boarding.penalty() != null) {
            penalty = boarding.penalty();
        } else if (route != null && route.distance() || flag(tx, CardConstants.FLAG_PASS_USED)) {
            penalty = tx.getAmount(); // the new trip is free at boarding
        } else if (open != null) {
            // the likeliest penalty whose remainder is a fare of the new ride, else the likeliest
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
