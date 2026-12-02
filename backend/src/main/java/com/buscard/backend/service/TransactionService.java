package com.buscard.backend.service;

import com.buscard.backend.domain.BlacklistSource;
import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.TransactionEntity;
import com.buscard.backend.repo.CardRepository;
import com.buscard.backend.repo.TransactionRepository;
import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.TxType;
import com.buscard.common.RsaKeys;
import com.buscard.common.TxRecord;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Verifies and reconciles card-signed transaction records. Records may arrive late or out of order; every post for
 * one card is serialized by locking the card row.
 */
@Service
public class TransactionService {

    private static final Duration CLOCK_TOLERANCE = Duration.ofMinutes(5);
    /** A monthly pass is sold for 30 days; allow for a calendar month. */
    private static final int MAX_PASS_DAYS = 31;

    private final CardRepository cards;
    private final TransactionRepository transactions;
    private final BlacklistService blacklist;
    private final TopUpVoucherService vouchers;
    private final FareService fares;
    private final TripService trips;
    private final CategoryHistoryService categories;
    private final UpgradeMarkers markers;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final Clock clock;

    public TransactionService(CardRepository cards, TransactionRepository transactions, BlacklistService blacklist,
                              TopUpVoucherService vouchers, FareService fares, TripService trips,
                              CategoryHistoryService categories, UpgradeMarkers markers, AuditService audit,
                              TransactionTemplate tx, Clock clock) {
        this.cards = cards;
        this.transactions = transactions;
        this.blacklist = blacklist;
        this.vouchers = vouchers;
        this.fares = fares;
        this.trips = trips;
        this.categories = categories;
        this.markers = markers;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
    }

    /** {@code passType}/{@code passRoute} are informational: the signed record decides. The expiry is not signed. */
    public TransactionEntity recordTransaction(String rawBase64, String signatureBase64,
                                               PassType passType, Integer passRoute, LocalDate passExpiry) {
        byte[] raw = decodeBase64(rawBase64, "rawBase64", TxRecord.LENGTH);
        byte[] sig = decodeBase64(signatureBase64, "signatureBase64", CardConstants.RSA_LEN);
        TxRecord record = parse(raw, sig);

        CardEntity known = cards.findById(record.cardId()).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy thẻ: " + record.cardId()));
        if (!record.verify(RsaKeys.fromBase64(known.getPublicKeyX509()))) {
            audit.record("TX_BAD_SIGNATURE", record.cardId(), "Bộ đếm " + record.counter(), false);
            throw new ApiException(HttpStatus.FORBIDDEN, "Chữ ký thẻ không hợp lệ cho giao dịch " + record.counter());
        }

        // A conflicting record must be committed as fraud evidence, so the error is raised after the transaction.
        Optional<TransactionEntity> stored = tx.execute(s -> {
            CardEntity card = cards.findForUpdate(record.cardId()).orElseThrow();
            Optional<TransactionEntity> existing =
                    transactions.findByCardIdAndTxCounter(record.cardId(), record.counter());
            if (existing.isPresent()) {
                if (existing.get().getRawHex().equals(CardCodec.hex(raw))) {
                    return existing;
                }
                reportFraud(card.getCardId(), "Hai giao dịch khác nhau cùng bộ đếm " + record.counter(),
                        existing.get().getRawHex() + " / " + CardCodec.hex(raw));
                return Optional.empty();
            }
            return Optional.of(accept(card, record, signatureBase64, passExpiry));
        });
        return stored.orElseThrow(() -> new ApiException(HttpStatus.CONFLICT,
                "Bộ đếm " + record.counter() + " đã có giao dịch khác nội dung, thẻ bị đưa vào danh sách đen"));
    }

    private TransactionEntity accept(CardEntity card, TxRecord record, String signatureBase64, LocalDate passExpiry) {
        TransactionEntity entity = transactions.save(new TransactionEntity(record.cardId(), record.counter(),
                record.type(), record.amount(), record.balanceAfter(), record.route(), record.station(),
                record.time(), record.flags(), CardCodec.hex(record.raw()), signatureBase64, true, clock.instant()));

        Set<Anomaly> anomalies = EnumSet.noneOf(Anomaly.class);
        if (blacklist.contains(card.getCardId())) {
            anomalies.add(Anomaly.BLACKLISTED_CARD);
        }
        if (record.time().isAfter(LocalDateTime.now(clock).plus(CLOCK_TOLERANCE))) {
            anomalies.add(Anomaly.FUTURE_TIME);
        }
        checkNeighbours(entity, anomalies);
        if (record.type() == TxType.TOP_UP) {
            switch (vouchers.redeem(card, record)) {
                case TRANSFER -> {
                    entity.setTransfer(true);
                    card.setPendingTransfer(0);
                    audit.record("CARD_TRANSFER_DONE", card.getCardId(),
                            record.amount() + " đ từ " + card.getReplaces(), true);
                }
                case NONE -> anomalies.add(Anomaly.UNAUTHORIZED_TOP_UP);
                case PAID, EXEMPT -> { }
            }
        }
        if (record.type() == TxType.BUY_PASS) {
            TopUpVoucherService.Redemption r = vouchers.redeemPass(card, record);
            switch (r.match()) {
                case PAID, TRANSFER -> {
                    boolean transfer = r.match() == TopUpVoucherService.Match.TRANSFER;
                    entity.setPassPurchase(r.voucher().getPassExpiry(), true, transfer);
                    entity.setPassSigned(true);
                    if (transfer) {
                        clearTransferPass(card, r.voucher().getPassExpiry());
                    }
                }
                case EXEMPT -> recordPassPurchase(card, entity, record, passExpiry);
                case NONE -> {
                    entity.setPassPurchase(passExpiry, false, false);
                    anomalies.add(Anomaly.UNAUTHORIZED_PASS);
                }
            }
        }
        if (record.counter() > card.getLastTxCounter()) {
            card.setBalance(record.balanceAfter());
            card.setLastTxCounter(record.counter());
        }
        card.setUpdatedAt(clock.instant());

        Anomaly.set(entity, anomalies);
        NavigableMap<Long, PassState> passes = replayPasses(card);
        Map<Long, TripService.TapContext> taps = trips.rebuild(card);
        checkFares(card, taps, passes);
        anomalies = Anomaly.of(entity);
        if (!anomalies.isEmpty()) {
            audit.record("TX_ANOMALY", card.getCardId(),
                    "Bộ đếm " + record.counter() + ": " + entity.getAnomaly(), false);
        }
        if (anomalies.contains(Anomaly.BALANCE_MISMATCH)) {
            reportFraud(card.getCardId(), "Lệch số dư tại bộ đếm " + record.counter(), null);
        }
        if (anomalies.contains(Anomaly.UNAUTHORIZED_TOP_UP)) {
            reportFraud(card.getCardId(), "Nạp tiền không có phiếu tại bộ đếm " + record.counter(),
                    record.amount() + " đ lúc " + record.time());
        }
        if (anomalies.contains(Anomaly.UNAUTHORIZED_PASS)) {
            reportFraud(card.getCardId(), "Mua vé tháng không có phiếu tại bộ đếm " + record.counter(),
                    record.amount() + " đ lúc " + record.time());
        }
        return entity;
    }

    /** Compares with the records just before and after, which may have arrived earlier or later. */
    private void checkNeighbours(TransactionEntity entity, Set<Anomaly> anomalies) {
        long counter = entity.getTxCounter();
        if (counter > 1) {
            Optional<TransactionEntity> previous = transactions.findByCardIdAndTxCounter(entity.getCardId(), counter - 1);
            if (previous.isEmpty()) {
                anomalies.add(Anomaly.COUNTER_GAP);
            } else if (!follows(previous.get().getBalanceAfter(), entity)) {
                anomalies.add(Anomaly.BALANCE_MISMATCH);
            }
        } else if (!follows(0, entity)) {
            anomalies.add(Anomaly.BALANCE_MISMATCH);
        }
        transactions.findByCardIdAndTxCounter(entity.getCardId(), counter + 1).ifPresent(next -> {
            Set<Anomaly> nextAnomalies = Anomaly.of(next);
            nextAnomalies.remove(Anomaly.COUNTER_GAP);
            if (!follows(entity.getBalanceAfter(), next)) {
                nextAnomalies.add(Anomaly.BALANCE_MISMATCH);
                anomalies.add(Anomaly.BALANCE_MISMATCH);
            }
            Anomaly.set(next, nextAnomalies);
        });
    }

    private static boolean follows(long balanceBefore, TransactionEntity t) {
        long delta = t.getTxType() == TxType.TOP_UP ? t.getAmount() : -t.getAmount();
        return balanceBefore + delta == t.getBalanceAfter();
    }

    /**
     * Notes what a BUY_PASS record bought. The card's pass itself is derived by {@link #replayPasses}. The type and
     * route are signed; the expiry is only the terminal's claim.
     */
    private void recordPassPurchase(CardEntity card, TransactionEntity entity, TxRecord record, LocalDate claim) {
        PassType type = record.purchasedPassType();
        if (type == null) {
            entity.setPassPurchase(claim, false, false);
            return;
        }
        int route = type == PassType.INTERLINE ? 0 : record.route();
        boolean transfer = record.amount() == 0 && type == card.getTransferPassType()
                && (type == PassType.INTERLINE || Integer.valueOf(route).equals(card.getTransferPassRoute()))
                && claim != null && claim.equals(card.getTransferPassExpiry());
        if (transfer) {
            clearTransferPass(card, claim);
        }
        entity.setPassPurchase(claim, transfer || record.amount() > 0 && record.amount() >= price(type, route, card),
                transfer);
    }

    private void clearTransferPass(CardEntity card, LocalDate expiry) {
        audit.record("CARD_PASS_TRANSFER_DONE", card.getCardId(), card.getTransferPassType() + " đến " + expiry, true);
        card.setTransferPassType(null);
        card.setTransferPassRoute(null);
        card.setTransferPassExpiry(null);
    }

    /** The pass a card holds after a purchase. */
    record PassState(PassType type, int route, LocalDate expiry) {

        boolean covers(int routeId, LocalDate day) {
            return type != PassType.NONE && expiry != null && !day.isAfter(expiry)
                    && (type == PassType.INTERLINE || route == routeId);
        }
    }

    /**
     * Rebuilds the card's pass from all its BUY_PASS records in counter order, so a late or withheld record is judged
     * as if it had arrived in order. Each paid purchase adds at most {@value #MAX_PASS_DAYS} days to the pass it
     * extends; a longer claim is capped, and flagged once no earlier record is missing. An underpaid or unknown
     * purchase is flagged and ignored. A purchase the issuer signed gets exactly the signed expiry; one nobody signed
     * is not recognised at all. The caller holds the card lock.
     *
     * @return the pass after each purchase, by counter
     */
    private NavigableMap<Long, PassState> replayPasses(CardEntity card) {
        NavigableMap<Long, PassState> states = new TreeMap<>();
        List<TransactionEntity> purchases =
                transactions.findByCardIdAndTxTypeOrderByTxCounterAsc(card.getCardId(), TxType.BUY_PASS);
        if (purchases.isEmpty()) {
            return states; // cards without purchase records keep what an older version stored
        }
        List<Long> counters = transactions.findCounters(card.getCardId());
        PassType type = PassType.NONE;
        int route = 0;
        LocalDate expiry = null;
        for (TransactionEntity t : purchases) {
            Set<Anomaly> flags = Anomaly.of(t);
            flags.remove(Anomaly.PASS_PRICE_MISMATCH);
            PassType bought = t.getFlags() == PassType.SINGLE_ROUTE.code ? PassType.SINGLE_ROUTE
                    : t.getFlags() == PassType.INTERLINE.code ? PassType.INTERLINE : null;
            int boughtRoute = bought == PassType.INTERLINE ? 0 : t.getRouteId();
            Boolean paid = t.getPassPaid() != null ? t.getPassPaid()
                    : bought != null && t.getAmount() > 0 && t.getAmount() >= price(bought, boughtRoute, card);
            if (flags.contains(Anomaly.UNAUTHORIZED_PASS)) {
                states.put(t.getTxCounter(), new PassState(type, route, expiry));
                continue;
            } else if (bought == null || !paid) {
                flags.add(Anomaly.PASS_PRICE_MISMATCH);
            } else if (t.isPassTransfer() || t.isPassSigned()) {
                type = bought;
                route = boughtRoute;
                expiry = t.getPassClaim();
            } else {
                LocalDate start = t.getTxTime().toLocalDate();
                if (type == bought && route == boughtRoute && expiry != null && expiry.isAfter(start)) {
                    start = expiry;
                }
                LocalDate latest = start.plusDays(MAX_PASS_DAYS);
                LocalDate claimed = t.getPassClaim() == null ? start.plusDays(30) : t.getPassClaim();
                if (claimed.isAfter(latest)) {
                    // with earlier records missing, the pass this one renews may not be known yet
                    if (!missingBefore(counters, t.getTxCounter())) {
                        flags.add(Anomaly.PASS_PRICE_MISMATCH); // paid for one month, claims more
                    }
                    claimed = latest;
                }
                type = bought;
                route = boughtRoute;
                expiry = claimed;
            }
            Anomaly.set(t, flags);
            states.put(t.getTxCounter(), new PassState(type, route, expiry));
        }
        card.setPassType(type);
        card.setPassRoute(route);
        card.setPassExpiry(expiry);
        return states;
    }

    /**
     * Compares what each ride charged with the backend fare for the card's category on that day, once no earlier
     * record is missing (the forgotten trip, the boarding stop and the pass in force are then known). Records stored
     * before fare checks existed are not judged.
     */
    private void checkFares(CardEntity card, Map<Long, TripService.TapContext> taps,
                            NavigableMap<Long, PassState> passes) {
        List<Long> counters = transactions.findCounters(card.getCardId());
        for (TransactionEntity t : transactions.findByCardIdOrderByTxCounterAsc(card.getCardId())) {
            if (t.isFareChecked() || (t.getTxType() != TxType.TAP_IN && t.getTxType() != TxType.TAP_OUT)
                    || t.getRecordedAt().isBefore(markers.since(UpgradeMarkers.FARE_CHECKS))
                    || missingBefore(counters, t.getTxCounter())) {
                continue;
            }
            t.setFareChecked(true);
            TripService.TapContext context = taps.get(t.getId());
            Set<Anomaly> flags = Anomaly.of(t);
            Long expected = expectedAmount(t, context, categories.at(card, t.getTxTime()));
            if (expected == null || expected != t.getAmount()) {
                flags.add(Anomaly.FARE_MISMATCH);
            }
            // underpaid for every category the card had lately: not an offline terminal behind a category change
            long cheapest = Long.MAX_VALUE;
            for (Category c : categories.within(card, t.getTxTime().minusDays(30), t.getTxTime())) {
                Long price = expectedAmount(t, context, c);
                cheapest = price == null ? cheapest : Math.min(cheapest, price);
            }
            boolean underpaid = cheapest != Long.MAX_VALUE && t.getAmount() < cheapest;
            boolean passMissing = false;
            if ((t.getFlags() & CardConstants.FLAG_PASS_USED) != 0) {
                LocalDate day = t.getTxType() == TxType.TAP_OUT && context != null && context.boardTime() != null
                        ? context.boardTime().toLocalDate() : t.getTxTime().toLocalDate();
                Map.Entry<Long, PassState> before = passes.lowerEntry(t.getTxCounter());
                PassState pass = before != null ? before.getValue() : passes.isEmpty()
                        ? new PassState(card.getPassType(), card.getPassRoute(), card.getPassExpiry()) : null;
                passMissing = pass == null || !pass.covers(t.getRouteId(), day);
                if (passMissing) {
                    flags.add(Anomaly.PASS_NOT_FOUND);
                }
            }
            Anomaly.set(t, flags);
            if (underpaid || passMissing) {
                reportFraud(card.getCardId(), (passMissing ? "Đi bằng vé tháng không có" : "Thu thiếu tiền vé")
                        + " tại bộ đếm " + t.getTxCounter(), t.getAmount() + " đ, tuyến " + t.getRouteId());
            }
        }
    }

    /** The fare plus penalty the ride should have charged, or null if it cannot be priced. */
    private Long expectedAmount(TransactionEntity t, TripService.TapContext context, Category category) {
        boolean pass = (t.getFlags() & CardConstants.FLAG_PASS_USED) != 0;
        try {
            if (t.getTxType() == TxType.TAP_OUT) {
                if (pass) {
                    return 0L;
                }
                if (context == null || context.boardStation() == null) {
                    return null;
                }
                return fares.quoteTrip(t.getRouteId(), category, context.boardStation(), t.getStationId()).fare();
            }
            FareService.FareQuote quote = fares.quoteTrip(t.getRouteId(), category, null, null);
            long ride = pass || quote.mode() == CardConstants.RouteMode.DISTANCE ? 0 : quote.fare();
            long penalty = 0;
            if ((t.getFlags() & CardConstants.FLAG_PENALTY) != 0 && context != null
                    && context.forgottenRoute() != null) {
                penalty = fares.quoteTrip(context.forgottenRoute(), category, null, null).penalty();
            }
            return ride + penalty;
        } catch (ApiException unknownRouteOrStation) {
            return null;
        }
    }

    /** Counters start at 1 and are unique, so fewer stored counters below {@code counter} means a gap. */
    private static boolean missingBefore(List<Long> sortedCounters, long counter) {
        long below = sortedCounters.stream().filter(c -> c < counter).count();
        return below < counter - 1;
    }

    private long price(PassType type, int route, CardEntity card) {
        try {
            return fares.quoteMonthlyPass(type, route, card.getCategory());
        } catch (ApiException unknownRoute) {
            return Long.MAX_VALUE;
        }
    }

    private void reportFraud(String cardId, String reason, String evidence) {
        blacklist.put(cardId, reason, BlacklistSource.FRAUD);
        audit.record("FRAUD_DETECTED", cardId, evidence == null ? reason : reason + ": " + evidence, false);
    }

    @Transactional(readOnly = true)
    public List<TransactionEntity> listByCard(String cardId) {
        return transactions.findByCardIdOrderByTxCounterDesc(cardId);
    }

    @Transactional(readOnly = true)
    public Page<TransactionEntity> search(String cardId, TxType type, LocalDate from, LocalDate to,
                                          boolean anomalyOnly, int page, int size) {
        Specification<TransactionEntity> spec = Specs.between("txTime", from, to);
        spec = spec.and(Specs.equal("cardId", cardId == null || cardId.isBlank() ? null : cardId))
                .and(Specs.equal("txType", type));
        if (anomalyOnly) {
            spec = spec.and((r, cq, cb) -> cb.isNotNull(r.get("anomaly")));
        }
        return transactions.findAll(spec, Specs.page(page, size, Sort.by(Sort.Direction.DESC, "id")));
    }

    private static TxRecord parse(byte[] raw, byte[] sig) {
        TxRecord record;
        try {
            record = TxRecord.fromRaw(raw, sig);
        } catch (RuntimeException e) { // bad type code or impossible date
            throw new ApiException(HttpStatus.BAD_REQUEST, "Bản ghi giao dịch không hợp lệ");
        }
        if (record.time() == null || record.counter() < 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Bản ghi giao dịch không hợp lệ");
        }
        return record;
    }

    private static byte[] decodeBase64(String value, String field, int expectedLength) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, field + ": base64 không hợp lệ");
        }
        if (bytes.length != expectedLength) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    field + " phải là " + expectedLength + " byte, nhận được " + bytes.length);
        }
        return bytes;
    }
}
