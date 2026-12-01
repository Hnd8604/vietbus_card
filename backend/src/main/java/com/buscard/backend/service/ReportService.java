package com.buscard.backend.service;

import com.buscard.backend.domain.BusRouteEntity;
import com.buscard.backend.repo.BlacklistRepository;
import com.buscard.backend.repo.BusRouteRepository;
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
import java.util.stream.Collectors;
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

    private record Key(LocalDate date, int routeId) implements Comparable<Key> {
        private static final Comparator<Key> ORDER =
                Comparator.comparing(Key::date).thenComparingInt(Key::routeId);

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

    private final TripRepository trips;
    private final TransactionRepository transactions;
    private final BusRouteRepository routes;
    private final BlacklistRepository blacklist;
    private final CardService cards;

    public ReportService(TripRepository trips, TransactionRepository transactions, BusRouteRepository routes,
                         BlacklistRepository blacklist, CardService cards) {
        this.trips = trips;
        this.transactions = transactions;
        this.routes = routes;
        this.blacklist = blacklist;
        this.cards = cards;
    }

    public List<Ridership> ridership(LocalDate from, LocalDate to, Integer routeId) {
        Map<Integer, String> codes = routeCodes();
        return trips.countRides(start(from, to), end(to)).stream()
                .filter(r -> routeId == null || r.getRoute() == routeId)
                .sorted(Comparator.comparing(RideCount::getDay).thenComparingInt(RideCount::getRoute))
                .map(r -> new Ridership(r.getDay(), r.getRoute(), codes.get(r.getRoute()), r.getRides(), r.getPassRides()))
                .toList();
    }

    public List<Revenue> revenue(LocalDate from, LocalDate to, Integer routeId) {
        LocalDateTime start = start(from, to);
        LocalDateTime end = end(to);
        Map<Key, Sums> sums = new TreeMap<>();
        collect(sums, transactions.sumFares(start, end), (s, v) -> s.fare += v);
        collect(sums, transactions.sumPenalties(start, end), (s, v) -> s.penalty += v);
        collect(sums, transactions.sumPasses(start, end), (s, v) -> s.pass += v);
        Map<Integer, String> codes = routeCodes();
        return sums.entrySet().stream()
                .filter(e -> routeId == null || e.getKey().routeId() == routeId)
                .map(e -> new Revenue(e.getKey().date(), e.getKey().routeId(), codes.get(e.getKey().routeId()),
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

    private static void collect(Map<Key, Sums> sums, List<DailyAmount> rows, BiConsumer<Sums, Long> add) {
        for (DailyAmount row : rows) {
            add.accept(sums.computeIfAbsent(new Key(row.getDay(), row.getRoute()), k -> new Sums()), row.getTotal());
        }
    }

    private Map<Integer, String> routeCodes() {
        Map<Integer, String> codes = routes.findAll().stream()
                .collect(Collectors.toMap(BusRouteEntity::getRouteId, BusRouteEntity::getCode));
        codes.put(0, INTERLINE_CODE);
        return codes;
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
