package com.buscard.backend.service;

import com.buscard.backend.domain.BlacklistSource;
import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.Role;
import com.buscard.backend.domain.TransactionEntity;
import com.buscard.backend.domain.TopUpVoucherEntity;
import com.buscard.backend.repo.CardRepository;
import com.buscard.backend.repo.TopUpVoucherRepository;
import com.buscard.backend.repo.TransactionRepository;
import com.buscard.backend.security.CurrentUser;
import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.TxType;
import com.buscard.common.RsaKeys;
import com.buscard.common.TxRecord;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashSet;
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
 * Xác minh và đối soát các bản ghi giao dịch có chữ ký thẻ. Bản ghi có thể đến muộn hoặc sai thứ tự; mọi lần gửi cho
 * một thẻ được tuần tự hóa bằng cách khóa dòng thẻ.
 */
@Service
public class TransactionService {

    private static final Duration CLOCK_TOLERANCE = Duration.ofMinutes(5);
    private static final Duration STALE_GAP = Duration.ofHours(72);
    /** Đồng hồ máy chạy chậm khiến chuyến đi trông cũ hơn một chút so với vé tháng mua ngay trước đó. */
    private static final Duration PASS_START_TOLERANCE = Duration.ofMinutes(15);
    /** Vé tháng bán theo 30 ngày; chừa khoảng cho một tháng dương lịch. */
    private static final int MAX_PASS_DAYS = 31;

    private final CardRepository cards;
    private final TransactionRepository transactions;
    private final BlacklistService blacklist;
    private final TopUpVoucherService vouchers;
    private final FareService fares;
    private final TripService trips;
    private final CategoryHistoryService categories;
    private final UpgradeMarkers markers;
    private final TopUpVoucherRepository vouchersSigned;
    private final RouteHistoryService routeHistory;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final Clock clock;

    public TransactionService(CardRepository cards, TransactionRepository transactions, BlacklistService blacklist,
                              TopUpVoucherService vouchers, FareService fares, TripService trips,
                              CategoryHistoryService categories, UpgradeMarkers markers,
                              TopUpVoucherRepository passVouchers, RouteHistoryService routeHistory, AuditService audit,
                              TransactionTemplate tx, Clock clock) {
        this.cards = cards;
        this.transactions = transactions;
        this.blacklist = blacklist;
        this.vouchers = vouchers;
        this.fares = fares;
        this.trips = trips;
        this.categories = categories;
        this.markers = markers;
        this.vouchersSigned = passVouchers;
        this.routeHistory = routeHistory;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
    }

    /** {@code passType}/{@code passRoute} chỉ để tham khảo: bản ghi đã ký mới quyết định. Hạn dùng không được ký. */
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

        warnIfOffRoute(record);

        // Bản ghi mâu thuẫn phải được commit làm bằng chứng gian lận, nên lỗi được ném sau giao dịch.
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

    /**
     * Máy quẹt được gán tuyến mà gửi bản ghi quẹt của tuyến khác: chỉ ghi nhật ký cảnh báo. Bản ghi vẫn được nhận,
     * vì nó có chữ ký thẻ và Backend phải đối soát đủ mọi bản ghi.
     */
    private void warnIfOffRoute(TxRecord record) {
        CurrentUser who = CurrentUser.get();
        boolean tap = record.type() == TxType.TAP_IN || record.type() == TxType.TAP_OUT;
        if (who.is(Role.TERMINAL) && who.routeId() != null && tap && record.route() != who.routeId()) {
            audit.independently(() -> {
                audit.record("TERMINAL_ROUTE_MISMATCH", record.cardId(), "Máy quẹt gán tuyến " + who.routeId()
                        + " gửi bản ghi tuyến " + record.route() + " (bộ đếm " + record.counter() + ")", false);
                return null;
            });
        }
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
        markStaleGaps(card, entity);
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
        RouteBook book = routeHistory.book();
        Map<Long, TripService.TapContext> taps = trips.rebuild(card, book);
        checkFares(card, taps, passes, book);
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

    /** So với các bản ghi ngay trước và ngay sau, những bản ghi này có thể đã đến sớm hơn hoặc muộn hơn. */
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
            nextAnomalies.remove(Anomaly.COUNTER_GAP_STALE);
            if (!follows(entity.getBalanceAfter(), next)) {
                nextAnomalies.add(Anomaly.BALANCE_MISMATCH);
                anomalies.add(Anomaly.BALANCE_MISMATCH);
            }
            Anomaly.set(next, nextAnomalies);
        });
    }

    /**
     * Khoảng trống vẫn còn 72 giờ sau khi bản ghi phía sau nó được gửi, trong khi bản ghi mới hơn vẫn tiếp tục đến, sẽ được
     * báo cáo: có thể ai đó đang giữ lại bản ghi. Bản thân nó không đủ căn cứ để cấm thẻ.
     */
    private void markStaleGaps(CardEntity card, TransactionEntity arriving) {
        Instant limit = clock.instant().minus(STALE_GAP);
        for (TransactionEntity t : transactions.findByCardIdOrderByTxCounterAsc(card.getCardId())) {
            if (t.getTxCounter() >= arriving.getTxCounter() || t == arriving) {
                break;
            }
            Set<Anomaly> flags = Anomaly.of(t);
            if (flags.contains(Anomaly.COUNTER_GAP) && !flags.contains(Anomaly.COUNTER_GAP_STALE)
                    && t.getRecordedAt().isBefore(limit)) {
                flags.add(Anomaly.COUNTER_GAP_STALE);
                Anomaly.set(t, flags);
                audit.record("COUNTER_GAP_STALE", card.getCardId(),
                        "Bộ đếm " + (t.getTxCounter() - 1) + " vẫn thiếu sau 72 giờ", false);
            }
        }
    }

    private static boolean follows(long balanceBefore, TransactionEntity t) {
        long delta = t.getTxType() == TxType.TOP_UP ? t.getAmount() : -t.getAmount();
        return balanceBefore + delta == t.getBalanceAfter();
    }

    /**
     * Ghi nhận bản ghi BUY_PASS đã mua gì. Vé tháng của thẻ được suy ra bởi {@link #replayPasses}. Loại và
     * tuyến được ký; hạn dùng chỉ là lời khai của máy.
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

    /**
     * Vé tháng thẻ đang giữ sau một lần mua. {@code start}: thời điểm mua (vé có hiệu lực từ ngày đó);
     * null nếu không rõ.
     */
    record PassState(PassType type, int route, LocalDateTime start, LocalDate expiry) {

        boolean covers(int routeId, LocalDate day) {
            return holds(routeId, day) && (start == null || !day.isBefore(start.toLocalDate()));
        }

        /** Không được bao phủ, nhưng chuyến đi nằm trong sai số đồng hồ trước lần mua. */
        boolean coversWithClockTolerance(int routeId, LocalDateTime ride) {
            return holds(routeId, ride.toLocalDate()) && start != null
                    && !ride.isBefore(start.minus(PASS_START_TOLERANCE));
        }

        private boolean holds(int routeId, LocalDate day) {
            return type != null && type != PassType.NONE && expiry != null && !day.isAfter(expiry)
                    && (type == PassType.INTERLINE || route == routeId);
        }
    }

    /**
     * Dựng lại vé tháng của thẻ từ mọi bản ghi BUY_PASS theo thứ tự bộ đếm, để bản ghi đến muộn hoặc bị giữ lại được xét
     * như thể đã đến đúng thứ tự. Mỗi lần mua có trả tiền cộng tối đa {@value #MAX_PASS_DAYS} ngày vào vé tháng nó
     * gia hạn; lời khai dài hơn bị cắt bớt, và bị gắn cờ khi không còn thiếu bản ghi nào trước đó. Lần mua trả thiếu hoặc không rõ
     * bị gắn cờ và bỏ qua. Lần mua bên phát hành đã ký nhận đúng hạn dùng đã ký; lần mua không ai ký
     * hoàn toàn không được công nhận. Bên gọi giữ khóa thẻ.
     *
     * @return vé tháng sau mỗi lần mua, theo bộ đếm
     */
    private NavigableMap<Long, PassState> replayPasses(CardEntity card) {
        NavigableMap<Long, PassState> states = new TreeMap<>();
        List<TransactionEntity> purchases =
                transactions.findByCardIdAndTxTypeOrderByTxCounterAsc(card.getCardId(), TxType.BUY_PASS);
        if (purchases.isEmpty()) {
            return states; // thẻ không có bản ghi mua giữ nguyên những gì phiên bản cũ đã lưu
        }
        List<Long> counters = transactions.findCounters(card.getCardId());
        PassType type = PassType.NONE;
        int route = 0;
        LocalDateTime from = null;
        LocalDate expiry = null;
        for (TransactionEntity t : purchases) {
            Set<Anomaly> flags = Anomaly.of(t);
            flags.remove(Anomaly.PASS_PRICE_MISMATCH);
            PassType boughtPass = t.getFlags() == PassType.SINGLE_ROUTE.code ? PassType.SINGLE_ROUTE
                    : t.getFlags() == PassType.INTERLINE.code ? PassType.INTERLINE : null;
            int boughtRoute = boughtPass == PassType.INTERLINE ? 0 : t.getRouteId();
            Boolean paid = t.getPassPaid() != null ? t.getPassPaid()
                    : boughtPass != null && t.getAmount() > 0
                    && t.getAmount() >= price(boughtPass, boughtRoute, card);
            LocalDateTime bought = t.getTxTime();
            boolean renews = type == boughtPass && route == boughtRoute && expiry != null
                    && !expiry.isBefore(bought.toLocalDate());
            if (flags.contains(Anomaly.UNAUTHORIZED_PASS)) {
                states.put(t.getTxCounter(), new PassState(type, route, from, expiry));
                continue;
            } else if (boughtPass == null || !paid) {
                flags.add(Anomaly.PASS_PRICE_MISMATCH);
            } else if (t.isPassTransfer() || t.isPassSigned()) {
                from = renews ? from : bought;
                type = boughtPass;
                route = boughtRoute;
                expiry = t.getPassClaim();
            } else {
                LocalDate start = bought.toLocalDate();
                if (type == boughtPass && route == boughtRoute && expiry != null && expiry.isAfter(start)) {
                    start = expiry;
                }
                LocalDate latest = start.plusDays(MAX_PASS_DAYS);
                LocalDate claimed = t.getPassClaim() == null ? start.plusDays(30) : t.getPassClaim();
                if (claimed.isAfter(latest)) {
                    // khi còn thiếu bản ghi trước đó, có thể chưa biết vé tháng mà lần này gia hạn
                    if (!missingBefore(counters, t.getTxCounter())) {
                        flags.add(Anomaly.PASS_PRICE_MISMATCH); // trả tiền cho một tháng nhưng khai nhiều hơn
                    }
                    claimed = latest;
                }
                from = renews ? from : bought;
                type = boughtPass;
                route = boughtRoute;
                expiry = claimed;
            }
            Anomaly.set(t, flags);
            states.put(t.getTxCounter(), new PassState(type, route, from, expiry));
        }
        card.setPassType(type);
        card.setPassRoute(route);
        card.setPassExpiry(expiry);
        return states;
    }

    /**
     * So số tiền mỗi chuyến đi đã trừ với giá vé backend. Mỗi chuyến đi được xét khi đến, với ngữ cảnh gần nhất
     * hiện có (lần quẹt lên của chuyến, chuyến quên quẹt xuống, vé tháng đang hiệu lực), và được xét lại mỗi khi
     * ngữ cảnh đó thay đổi, ví dụ khi một bản ghi còn thiếu đến nơi. Khi thiếu ngữ cảnh, việc xét giả định trường hợp
     * rẻ nhất cho hành khách mà vẫn nhất quán với các bản ghi đã biết. Bản ghi lưu trước khi có kiểm tra giá vé
     * không bị xét.
     */
    private void checkFares(CardEntity card, Map<Long, TripService.TapContext> taps,
                            NavigableMap<Long, PassState> passes, RouteBook book) {
        List<Long> counters = transactions.findCounters(card.getCardId());
        List<TopUpVoucherEntity> signedPasses = null;
        List<TransactionEntity> all = transactions.findByCardIdOrderByTxCounterAsc(card.getCardId());
        NavigableMap<Long, TransactionEntity> byCounter = new TreeMap<>();
        all.forEach(t -> byCounter.put(t.getTxCounter(), t));
        Map<Long, LocalDateTime> recon = ReconTime.byCounter(all, clock.getZone());
        Map<Long, LocalDateTime> prior = ReconTime.priorByCounter(all, clock.getZone());
        markTimeRegressions(card, all, recon);
        for (TransactionEntity t : all) {
            if ((t.getTxType() != TxType.TAP_IN && t.getTxType() != TxType.TAP_OUT)
                    || t.getRecordedAt().isBefore(markers.since(UpgradeMarkers.FARE_CHECKS))) {
                continue;
            }
            TripService.TapContext context = taps.get(t.getId());
            boolean gapBefore = missingBefore(counters, t.getTxCounter());
            boolean uncertain = context == null || context.sourceCounter() == null ? gapBefore
                    : missingBetween(counters, context.sourceCounter(), t.getTxCounter());
            Map.Entry<Long, PassState> pass = passes.lowerEntry(t.getTxCounter());
            Map.Entry<Long, TransactionEntity> known = byCounter.lowerEntry(t.getTxCounter());
            LocalDateTime at = recon.get(t.getTxCounter());
            String key = contextKey(context, uncertain, gapBefore, pass) + "|" + (known == null ? 0 : known.getKey())
                    + "|" + at.toEpochSecond(ZoneOffset.UTC) / 60;
            LocalDateTime before = prior.get(t.getTxCounter());
            if (boardingUnknown(t, uncertain) && before != null) {
                key += "|" + before.toEpochSecond(ZoneOffset.UTC) / 60; // cửa sổ bên dưới phụ thuộc vào nó
            }
            if (key.equals(t.getFareContext())) {
                continue;
            }
            boolean judgedBefore = t.isFareChecked() && t.getFareContext() == null && !gapBefore;
            t.setFareContext(key);
            if (judgedBefore) {
                continue; // đã được phiên bản trước xét đầy đủ, không thiếu gì
            }
            t.setFareChecked(true);
            if (signedPasses == null && gapBefore) {
                signedPasses = vouchersSigned.findSignedPasses(card.getCardId());
            }
            judgeFare(card, t, context, uncertain, gapBefore, pass, passes.isEmpty(), signedPasses, book, recon,
                    before);
            if (known != null && known.getKey() < t.getTxCounter() - 1) {
                checkMoneyAcrossGap(card, known.getValue(), t, context, pass, passes.isEmpty(), signedPasses, book,
                        recon);
            }
        }
    }

    /**
     * Bản ghi ghi ngày sớm hơn quá {@link ReconTime#REGRESSION_LIMIT} so với một bản ghi thẻ đã tạo trước đó bị gắn cờ
     * và ghi nhật ký; đồng hồ máy có thể lệch, nên riêng điều này chưa phải gian lận. Thời điểm đối soát chỉ tăng khi
     * bản ghi đến, nên cờ không bao giờ bị gỡ.
     */
    private void markTimeRegressions(CardEntity card, List<TransactionEntity> all, Map<Long, LocalDateTime> recon) {
        for (TransactionEntity t : all) {
            Set<Anomaly> flags = Anomaly.of(t);
            LocalDateTime at = recon.get(t.getTxCounter());
            if (!flags.contains(Anomaly.TIME_REGRESSION) && ReconTime.regressed(t, at)) {
                flags.add(Anomaly.TIME_REGRESSION);
                Anomaly.set(t, flags);
                audit.record("TIME_REGRESSION", card.getCardId(), "Bộ đếm " + t.getTxCounter() + " ghi lúc "
                        + t.getTxTime() + ", sớm hơn giao dịch trước của thẻ (" + at + ")", false);
            }
        }
    }

    private static String contextKey(TripService.TapContext c, boolean uncertain, boolean gapBefore,
                                     Map.Entry<Long, PassState> pass) {
        String ctx = c == null ? "-" : c.forgottenRoute() + "/" + c.boardStation() + "/" + c.sourceCounter()
                + (c.unknownStop() ? "/x" : "");
        String p = pass == null ? "-" : pass.getKey() + "/" + pass.getValue().type().code + "/"
                + pass.getValue().route() + "/" + pass.getValue().start() + "/" + pass.getValue().expiry();
        return ctx + "|" + (uncertain ? 'u' : 'k') + (gapBefore ? 'g' : 'n') + "|" + p;
    }

    private void judgeFare(CardEntity card, TransactionEntity t, TripService.TapContext context, boolean uncertain,
                           boolean gapBefore, Map.Entry<Long, PassState> pass, boolean noPurchases,
                           List<TopUpVoucherEntity> signedPasses, RouteBook book, Map<Long, LocalDateTime> recon,
                           LocalDateTime prior) {
        Set<Anomaly> flags = Anomaly.of(t);
        flags.remove(Anomaly.FARE_MISMATCH);
        flags.remove(Anomaly.PASS_NOT_FOUND);
        flags.remove(Anomaly.UNKNOWN_STOP);
        boolean unknownStop = context != null && context.unknownStop();
        if (unknownStop) {
            flags.add(Anomaly.UNKNOWN_STOP);
        }
        // đồng hồ của máy không quyết định gì: các cửa sổ nằm quanh thời điểm đối soát
        LocalDateTime time = recon.get(t.getTxCounter());
        // đồng hồ thẻ chính xác đến phút và có thể lệch vài phút
        boolean matches = false;
        for (Category c : categories.within(card, time.minusMinutes(10), time.plusMinutes(10))) {
            matches |= prices(book, t, time, context, c, uncertain).exact().contains(t.getAmount());
        }
        if (!matches) {
            flags.add(Anomaly.FARE_MISMATCH);
        }
        // trả thiếu với mọi đối tượng thẻ có gần đây và mọi giá vé có hiệu lực quanh chuyến đi: không phải do máy
        // ngoại tuyến chưa cập nhật thay đổi đối tượng hoặc giá vé
        long cheapest = Long.MAX_VALUE;
        for (Category c : categories.within(card, time.minus(RouteBook.LOOKBACK), time.plus(RouteBook.LOOKAHEAD))) {
            cheapest = Math.min(cheapest, prices(book, t, time, context, c, uncertain).floor());
        }
        boolean underpaid = cheapest != Long.MAX_VALUE && t.getAmount() < cheapest;

        boolean passMissing = false;
        if ((t.getFlags() & CardConstants.FLAG_PASS_USED) != 0) {
            int route = t.getRouteId();
            List<RideTime> rides = rideTimes(t, context, uncertain, time, recon, prior);
            List<PassState> candidates = passesInForce(card, pass, noPurchases, gapBefore, signedPasses);
            // vé tháng phải còn hiệu lực lúc đi và vẫn còn hiệu lực lúc đối soát
            boolean covered = rides.stream().anyMatch(r -> candidates.stream()
                    .anyMatch(p -> p.covers(route, r.ride().toLocalDate()) && p.covers(route, r.latest().toLocalDate())));
            passMissing = !covered;
            if (passMissing) {
                flags.add(Anomaly.PASS_NOT_FOUND);
                passMissing = rides.stream().noneMatch(r -> candidates.stream().anyMatch(p -> excused(p, route, r)));
            }
        }
        Anomaly.set(t, flags);
        if (unknownStop) {
            reportFraud(card.getCardId(), "Quẹt thẻ ở tuyến hoặc trạm không tồn tại tại bộ đếm " + t.getTxCounter(),
                    "tuyến " + t.getRouteId() + ", trạm " + t.getStationId()
                            + (context.boardStation() == null ? "" : ", trạm lên " + context.boardStation()));
        }
        if (underpaid || passMissing) {
            reportFraud(card.getCardId(), (passMissing ? "Đi bằng vé tháng không có" : "Thu thiếu tiền vé")
                    + " tại bộ đếm " + t.getTxCounter(), t.getAmount() + " đ, tuyến " + t.getRouteId());
        }
    }

    /**
     * Thời điểm chuyến đi bằng vé tháng diễn ra ({@code ride}) và thời điểm đối soát của chuyến đó ({@code latest}). Lần quẹt xuống
     * miễn phí theo ngày lên xe của nó.
     */
    private record RideTime(LocalDateTime ride, LocalDateTime latest) {
    }

    /** Lần quẹt xuống mà lần quẹt lên có thể nằm trong số bản ghi còn thiếu. */
    private static boolean boardingUnknown(TransactionEntity t, boolean uncertain) {
        return t.getTxType() == TxType.TAP_OUT && uncertain && (t.getFlags() & CardConstants.FLAG_PASS_USED) != 0;
    }

    /**
     * Các thời điểm một chuyến đi bằng vé tháng có thể đã diễn ra. Lần quẹt lên đi vào đúng thời gian của nó; lần quẹt xuống đi vào thời gian quẹt lên của
     * chuyến. Khi lần quẹt lên đó có thể còn thiếu (đến muộn hoặc nằm trong khoảng trống), chuyến có thể đã bắt đầu bất kỳ lúc nào trong
     * {@link ReconTime#REGRESSION_LIMIT} trước lần quẹt xuống: thử thời điểm muộn nhất của mỗi ngày trong cửa sổ đó,
     * đối soát sau các bản ghi đã biết trước lần quẹt xuống ({@code prior}).
     */
    private static List<RideTime> rideTimes(TransactionEntity t, TripService.TapContext context, boolean uncertain,
                                            LocalDateTime time, Map<Long, LocalDateTime> recon, LocalDateTime prior) {
        List<RideTime> result = new ArrayList<>();
        boolean fromBoarding = t.getTxType() == TxType.TAP_OUT && context != null && context.boardTime() != null;
        if (fromBoarding) {
            result.add(new RideTime(context.boardTime(), recon.getOrDefault(context.sourceCounter(), time)));
        } else {
            result.add(new RideTime(t.getTxTime(), time));
        }
        if (boardingUnknown(t, uncertain)) {
            LocalDateTime alighted = t.getTxTime();
            LocalDateTime earliest = alighted.minus(ReconTime.REGRESSION_LIMIT);
            for (LocalDate day = earliest.toLocalDate(); day.isBefore(alighted.toLocalDate()); day = day.plusDays(1)) {
                LocalDateTime boarded = day.plusDays(1).atStartOfDay().minusNanos(1);
                result.add(new RideTime(boarded, prior != null && prior.isAfter(boarded) ? prior : boarded));
            }
            result.add(new RideTime(alighted, prior != null && prior.isAfter(alighted) ? prior : alighted));
        }
        return result;
    }

    /**
     * Chuyến đi bằng vé tháng không được bao phủ nhưng vẫn không phải gian lận: ngay trước lần mua (đồng hồ máy chậm), hoặc được bao phủ
     * lúc đi và bị lùi ngày so với thời điểm đối soát không quá
     * {@link ReconTime#REGRESSION_LIMIT} (một máy khác của thẻ chạy nhanh).
     */
    private static boolean excused(PassState p, int route, RideTime r) {
        return p.coversWithClockTolerance(route, r.ride()) && p.covers(route, r.latest().toLocalDate())
                || p.covers(route, r.ride().toLocalDate()) && !ReconTime.regressed(r.ride(), r.latest());
    }

    /**
     * Các vé tháng có thể đang hiệu lực cho một chuyến đi: vé đã đối soát, và khi còn thiếu bản ghi trước đó thì cả mọi
     * vé bên phát hành đã ký, vì lần mua của nó có thể nằm trong số đó.
     */
    private List<PassState> passesInForce(CardEntity card, Map.Entry<Long, PassState> pass, boolean noPurchases,
                                          boolean gapBefore, List<TopUpVoucherEntity> signedPasses) {
        List<PassState> result = new ArrayList<>();
        if (pass != null) {
            result.add(pass.getValue());
        } else if (noPurchases) {
            result.add(new PassState(card.getPassType(), card.getPassRoute(), null, card.getPassExpiry()));
        }
        if (gapBefore && signedPasses != null) {
            for (TopUpVoucherEntity v : signedPasses) {
                result.add(new PassState(v.getPassType(), v.getPassRoute() == null ? 0 : v.getPassRoute(),
                        v.getPayloadTime(), v.getPassExpiry()));
            }
        }
        return result;
    }

    /**
     * Số tiền rời khỏi thẻ qua một khoảng trống phải trả cho những gì khoảng trống đó phải chứa. Lần quẹt lên không có
     * tiền phạt sau một chuyến theo chặng còn mở trước khoảng trống nghĩa là khoảng trống chứa ít nhất một lần quẹt xuống; nếu
     * số tiền thiếu qua khoảng trống (tính cả các lần nạp đã ký mà bản ghi chưa đến) nhỏ hơn lần quẹt xuống
     * rẻ nhất thẻ có thể đã thực hiện, thì một bản ghi bị giấu đã đóng chuyến miễn phí.
     */
    private void checkMoneyAcrossGap(CardEntity card, TransactionEntity known, TransactionEntity t,
                                     TripService.TapContext context, Map.Entry<Long, PassState> pass,
                                     boolean noPurchases, List<TopUpVoucherEntity> signedPasses,
                                     RouteBook book, Map<Long, LocalDateTime> recon) {
        if (t.getTxType() != TxType.TAP_IN || (t.getFlags() & CardConstants.FLAG_PENALTY) != 0
                || context == null || context.forgottenRoute() == null) {
            return;
        }
        int openRoute = context.forgottenRoute();
        LocalDate boarded = known.getTxTime().toLocalDate();
        LocalDateTime boardedRecon = recon.get(known.getTxCounter());
        LocalDate boardedLatest = boardedRecon.toLocalDate();
        // một máy khác chạy nhanh có thể khiến lần lên xe trông muộn hơn vé tháng, như với chuyến đi bằng vé tháng
        boolean skewed = !ReconTime.regressed(known.getTxTime(), boardedRecon);
        if (passesInForce(card, pass, noPurchases, true, signedPasses).stream()
                .anyMatch(p -> p.covers(openRoute, boarded) && (p.covers(openRoute, boardedLatest) || skewed))) {
            return; // lần quẹt xuống có thể đã miễn phí
        }
        LocalDateTime time = recon.get(t.getTxCounter());
        LocalDateTime from = known.getTxTime().minusMinutes(10);
        LocalDateTime to = time.plusMinutes(10);
        long topUps = vouchersSigned.findUnmatchedTopUps(card.getCardId()).stream()
                .filter(v -> !v.getPayloadTime().isBefore(from) && !v.getPayloadTime().isAfter(to))
                .mapToLong(TopUpVoucherEntity::getAmount).sum();
        long missing = known.getBalanceAfter() + topUps - (t.getBalanceAfter() + t.getAmount());
        long cheapestTapOut = Long.MAX_VALUE;
        for (Category c : categories.within(card, time.minus(RouteBook.LOOKBACK), time.plus(RouteBook.LOOKAHEAD))) {
            for (RouteConfig r : book.around(openRoute, time)) {
                if (r.distance()) {
                    cheapestTapOut = Math.min(cheapestTapOut, FareService.rideFare(r, c, null, null));
                }
            }
        }
        if (cheapestTapOut != Long.MAX_VALUE && missing < cheapestTapOut) {
            Set<Anomaly> flags = Anomaly.of(t);
            flags.add(Anomaly.FARE_MISMATCH);
            Anomaly.set(t, flags);
            reportFraud(card.getCardId(), "Chuyến theo chặng tuyến " + openRoute + " bị đóng bằng bản ghi bị giấu"
                    + " trước bộ đếm " + t.getTxCounter(), "thiếu " + missing + " đ, quẹt xuống rẻ nhất "
                    + cheapestTapOut + " đ");
        }
    }

    /**
     * Số tiền chuyến đi có thể trừ chính đáng: {@code exact} chứa mọi số tiền khớp với một cấu hình tuyến nào đó
     * có hiệu lực quanh chuyến đi, và rỗng nếu không tính giá được chuyến đi; {@code floor} là mức tối thiểu phải
     * trừ, hoặc {@link Long#MAX_VALUE} nếu không biết gì.
     */
    private record Prices(Set<Long> exact, long floor) {

        static Prices of(Set<Long> exact) {
            return new Prices(exact, exact.stream().mapToLong(Long::longValue).min().orElse(Long.MAX_VALUE));
        }
    }

    /**
     * Tính giá chuyến đi cho thẻ thuộc {@code category} theo mọi cấu hình của tuyến có hiệu lực quanh nó. Khi không có
     * ngữ cảnh chắc chắn thì trạm lên bất kỳ (quẹt xuống) hoặc tuyến theo chặng bất kỳ làm chuyến quên quẹt (phạt) đều có thể.
     * Lần quẹt lên trên tuyến không tính giá được vẫn nợ tiền phạt của chuyến nó để mở.
     */
    private Prices prices(RouteBook book, TransactionEntity t, LocalDateTime time, TripService.TapContext context,
                          Category category, boolean uncertain) {
        boolean pass = (t.getFlags() & CardConstants.FLAG_PASS_USED) != 0;
        List<RouteConfig> versions = book.around(t.getRouteId(), time);
        if (t.getTxType() == TxType.TAP_OUT) {
            if (pass) {
                return Prices.of(Set.of(0L));
            }
            boolean certain = context != null && context.boardStation() != null && !uncertain;
            Set<Long> result = new HashSet<>();
            for (RouteConfig r : versions) {
                if (!r.hasStation(t.getStationId())) {
                    continue;
                }
                for (int from : certain ? Set.of(context.boardStation()) : r.stations()) {
                    if (r.hasStation(from)) {
                        result.add(FareService.rideFare(r, category, from, t.getStationId()));
                    }
                }
            }
            if (result.isEmpty() && certain && versions.stream().anyMatch(r -> r.hasStation(context.boardStation()))
                    && versions.stream().anyMatch(r -> r.hasStation(t.getStationId()))) {
                return anyTapOut(versions, category);
            }
            return Prices.of(result);
        }
        Set<Long> rides = new HashSet<>();
        for (RouteConfig r : versions) {
            rides.add(pass || r.distance() ? 0L : FareService.rideFare(r, category, null, null));
        }
        if ((t.getFlags() & CardConstants.FLAG_PENALTY) == 0) {
            return Prices.of(rides);
        }
        Set<Long> penalties = new HashSet<>();
        if (context != null && context.forgottenRoute() != null && !uncertain) {
            book.around(context.forgottenRoute(), time).forEach(r -> penalties.add(FareService.penalty(r, category)));
        } else if (!uncertain) {
            penalties.add(0L); // không có chuyến quên quẹt, nên không nợ tiền phạt
        } else {
            book.allAround(time).stream().filter(RouteConfig::distance)
                    .forEach(r -> penalties.add(FareService.penalty(r, category)));
            if (penalties.isEmpty()) {
                penalties.add(0L);
            }
        }
        Set<Long> result = new HashSet<>();
        for (long ride : rides) {
            for (long penalty : penalties) {
                result.add(ride + penalty);
            }
        }
        long floor = rides.stream().mapToLong(Long::longValue).min().orElse(0L)
                + penalties.stream().mapToLong(Long::longValue).min().orElse(0L);
        return new Prices(result, rides.isEmpty() && penalties.isEmpty() ? Long.MAX_VALUE : floor);
    }

    /**
     * Lần quẹt xuống mà trạm lên và trạm xuống chưa bao giờ cùng nằm trên một cấu hình: bất kỳ giá quẹt xuống nào một
     * cấu hình có thể tính đều đúng, và mức sàn là lần quẹt xuống rẻ nhất của mọi cấu hình theo chặng (một
     * trạm, hoặc giá cơ bản nếu tuyến chỉ tính có vậy).
     */
    private static Prices anyTapOut(List<RouteConfig> versions, Category category) {
        Set<Long> exact = new HashSet<>();
        long floor = Long.MAX_VALUE;
        for (RouteConfig r : versions) {
            List<Integer> stops = new ArrayList<>(r.stations());
            if (stops.size() < 2 || !r.distance()) {
                long base = FareService.rideFare(r, category, null, null);
                exact.add(base);
                floor = r.distance() ? Math.min(floor, base) : floor;
                continue;
            }
            for (int from : stops) {
                for (int to : stops) {
                    if (from != to) {
                        long fare = FareService.rideFare(r, category, from, to);
                        exact.add(fare);
                        floor = Math.min(floor, fare);
                    }
                }
            }
        }
        return new Prices(exact, floor == Long.MAX_VALUE ? Prices.of(exact).floor() : floor);
    }

    /** True nếu thiếu bộ đếm nào nằm hẳn giữa {@code from} và {@code to}. */
    private static boolean missingBetween(List<Long> sortedCounters, long from, long to) {
        long present = sortedCounters.stream().filter(c -> c > from && c < to).count();
        return present < to - from - 1;
    }

    /** Bộ đếm bắt đầu từ 1 và là duy nhất, nên số bộ đếm đã lưu dưới {@code counter} ít hơn nghĩa là có khoảng trống. */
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
        } catch (RuntimeException e) { // mã loại sai hoặc ngày không thể có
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
