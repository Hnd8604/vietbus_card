package com.buscard.backend.service;

import com.buscard.backend.domain.TransactionEntity;
import com.buscard.backend.domain.TripEntity;
import com.buscard.backend.repo.BlacklistRepository;
import com.buscard.backend.repo.TransactionRepository;
import com.buscard.backend.repo.TransactionRepository.DailyAmount;
import com.buscard.backend.repo.TripRepository;
import com.buscard.backend.repo.TripRepository.RideCount;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.ToLongFunction;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Ridership and revenue statistics. Money is counted on the day the card was charged. */
@Service
@Transactional(readOnly = true)
public class ReportService {

    private static final String INTERLINE_CODE = "LIÊN TUYẾN";

    public record Ridership(LocalDate date, int routeId, String routeCode, long rides, long passRides) {
    }

    public record Revenue(LocalDate date, int routeId, String routeCode,
                          long fareRevenue, long penaltyRevenue, long passRevenue) {
    }

    public record Summary(long rides, long passRides, long fareRevenue, long penaltyRevenue, long passRevenue,
                          long topUpTotal, long activeCards, long blacklistedCards, long anomalies) {
    }

    /** A report row: one route on one day, split by code on a day the route's code changed. */
    private record Key(LocalDate date, int routeId, String code) implements Comparable<Key> {
        private static final Comparator<Key> ORDER = Comparator.comparing(Key::date).thenComparingInt(Key::routeId)
                .thenComparing(Key::code, Comparator.nullsFirst(Comparator.naturalOrder()));

        @Override
        public int compareTo(Key o) {
            return ORDER.compare(this, o);
        }
    }

    private static final class Sums {
        private long fare;
        private long penalty;
        private long pass;
    }

    private static final class Counts {
        private long rides;
        private long passRides;
    }

    /** The records behind one aggregated row. */
    private interface Detail {
        List<TransactionEntity> find(int route, LocalDateTime start, LocalDateTime end);
    }

    private final TripRepository trips;
    private final TransactionRepository transactions;
    private final RouteHistoryService routeHistory;
    private final BlacklistRepository blacklist;
    private final CardService cards;

    public ReportService(TripRepository trips, TransactionRepository transactions, RouteHistoryService routeHistory,
                         BlacklistRepository blacklist, CardService cards) {
        this.trips = trips;
        this.transactions = transactions;
        this.routeHistory = routeHistory;
        this.blacklist = blacklist;
        this.cards = cards;
    }

    /** Route codes are the ones in force when the ride happened, also for deleted or re-created routes. */
    public List<Ridership> ridership(LocalDate from, LocalDate to, Integer routeId) {
        RouteCodes codes = routeHistory.codes();
        Map<Key, Counts> counts = new TreeMap<>();
        for (RideCount r : trips.countRides(start(from, to), end(to))) {
            if (routeId != null && r.getRoute() != routeId) {
                continue;
            }
            LocalDate day = r.getDay();
            if (codes.changesOn(r.getRoute(), day)) {
                for (TripEntity t : trips.findByRouteIdAndBoardTimeGreaterThanEqualAndBoardTimeLessThan(r.getRoute(),
                        day.atStartOfDay(), day.plusDays(1).atStartOfDay())) {
                    Counts c = counts.computeIfAbsent(new Key(day, r.getRoute(),
                            code(codes, r.getRoute(), t.getBoardTime())), k -> new Counts());
                    c.rides++;
                    c.passRides += t.isPassUsed() ? 1 : 0;
                }
            } else {
                Counts c = counts.computeIfAbsent(new Key(day, r.getRoute(),
                        code(codes, r.getRoute(), day.atStartOfDay())), k -> new Counts());
                c.rides += r.getRides();
                c.passRides += r.getPassRides();
            }
        }
        return counts.entrySet().stream()
                .map(e -> new Ridership(e.getKey().date(), e.getKey().routeId(), e.getKey().code(),
                        e.getValue().rides, e.getValue().passRides))
                .toList();
    }

    public List<Revenue> revenue(LocalDate from, LocalDate to, Integer routeId) {
        LocalDateTime start = start(from, to);
        LocalDateTime end = end(to);
        RouteCodes codes = routeHistory.codes();
        Map<Key, Sums> sums = new TreeMap<>();
        collect(sums, codes, routeId, transactions.sumFares(start, end), transactions::findFares,
                TransactionEntity::getFarePart, (s, v) -> s.fare += v);
        collect(sums, codes, routeId, transactions.sumPenalties(start, end), transactions::findPenalties,
                TransactionEntity::getPenaltyPart, (s, v) -> s.penalty += v);
        collect(sums, codes, routeId, transactions.sumPasses(start, end), transactions::findPasses,
                TransactionEntity::getAmount, (s, v) -> s.pass += v);
        return sums.entrySet().stream()
                .map(e -> new Revenue(e.getKey().date(), e.getKey().routeId(), e.getKey().code(),
                        e.getValue().fare, e.getValue().penalty, e.getValue().pass))
                .toList();
    }

    public Summary summary(LocalDate from, LocalDate to) {
        LocalDateTime start = start(from, to);
        LocalDateTime end = end(to);
        List<Ridership> rides = ridership(from, to, null);
        List<Revenue> revenue = revenue(from, to, null);
        return new Summary(
                rides.stream().mapToLong(Ridership::rides).sum(),
                rides.stream().mapToLong(Ridership::passRides).sum(),
                revenue.stream().mapToLong(Revenue::fareRevenue).sum(),
                revenue.stream().mapToLong(Revenue::penaltyRevenue).sum(),
                revenue.stream().mapToLong(Revenue::passRevenue).sum(),
                transactions.sumTopUps(start, end),
                cards.countActive(), blacklist.count(), transactions.countAnomalies(start, end));
    }

    private static void collect(Map<Key, Sums> sums, RouteCodes codes, Integer routeId, List<DailyAmount> rows,
                                Detail detail, ToLongFunction<TransactionEntity> part, BiConsumer<Sums, Long> add) {
        for (DailyAmount row : rows) {
            int route = row.getRoute();
            if (routeId != null && route != routeId) {
                continue;
            }
            LocalDate day = row.getDay();
            if (route != 0 && codes.changesOn(route, day)) {
                for (TransactionEntity t : detail.find(route, day.atStartOfDay(), day.plusDays(1).atStartOfDay())) {
                    add.accept(sums.computeIfAbsent(new Key(day, route, code(codes, route, t.getTxTime())),
                            k -> new Sums()), part.applyAsLong(t));
                }
            } else {
                add.accept(sums.computeIfAbsent(new Key(day, route, code(codes, route, day.atStartOfDay())),
                        k -> new Sums()), row.getTotal());
            }
        }
    }

    private static String code(RouteCodes codes, int route, LocalDateTime time) {
        return route == 0 ? INTERLINE_CODE : codes.at(route, time);
    }

    private static LocalDateTime start(LocalDate from, LocalDate to) {
        Specs.checkRange(from, to);
        return (from == null ? LocalDate.of(1970, 1, 1) : from).atStartOfDay();
    }

    /** Exclusive. */
    private static LocalDateTime end(LocalDate to) {
        return (to == null ? LocalDate.of(9999, 1, 1) : to.plusDays(1)).atStartOfDay();
    }
}
