package com.buscard.backend.service;

import com.buscard.backend.domain.BlacklistSource;
import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.TransactionEntity;
import com.buscard.backend.repo.CardRepository;
import com.buscard.backend.repo.TransactionRepository;
import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants;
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

    /** Anomaly codes, in the order they are listed in the API. */
    enum Anomaly {
        BALANCE_MISMATCH, COUNTER_GAP, BLACKLISTED_CARD, FUTURE_TIME, UNAUTHORIZED_TOP_UP, PASS_PRICE_MISMATCH
    }

    private static final Duration CLOCK_TOLERANCE = Duration.ofMinutes(5);
    /** A monthly pass is sold for 30 days; allow for a calendar month. */
    private static final int MAX_PASS_DAYS = 31;

    private final CardRepository cards;
    private final TransactionRepository transactions;
    private final BlacklistService blacklist;
    private final TopUpVoucherService vouchers;
    private final FareService fares;
    private final TripService trips;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final Clock clock;

    public TransactionService(CardRepository cards, TransactionRepository transactions, BlacklistService blacklist,
                              TopUpVoucherService vouchers, FareService fares, TripService trips, AuditService audit,
                              TransactionTemplate tx, Clock clock) {
        this.cards = cards;
        this.transactions = transactions;
        this.blacklist = blacklist;
        this.vouchers = vouchers;
        this.fares = fares;
        this.trips = trips;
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
                case TOP_UP, EXEMPT -> { }
            }
        }
        if (record.type() == TxType.BUY_PASS) {
            applyPass(card, record, passExpiry, anomalies);
        }
        if (record.counter() > card.getLastTxCounter()) {
            card.setBalance(record.balanceAfter());
            card.setLastTxCounter(record.counter());
        }
        card.setUpdatedAt(clock.instant());

        setAnomalies(entity, anomalies);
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
        trips.rebuild(card);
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
            Set<Anomaly> nextAnomalies = anomaliesOf(next);
            nextAnomalies.remove(Anomaly.COUNTER_GAP);
            if (!follows(entity.getBalanceAfter(), next)) {
                nextAnomalies.add(Anomaly.BALANCE_MISMATCH);
                anomalies.add(Anomaly.BALANCE_MISMATCH);
            }
            setAnomalies(next, nextAnomalies);
        });
    }

    private static boolean follows(long balanceBefore, TransactionEntity t) {
        long delta = t.getTxType() == TxType.TOP_UP ? t.getAmount() : -t.getAmount();
        return balanceBefore + delta == t.getBalanceAfter();
    }

    /** The type is signed (flags) and so is the route; an underpaid pass is never recognised by the backend. */
    private void applyPass(CardEntity card, TxRecord record, LocalDate claimedExpiry, Set<Anomaly> anomalies) {
        PassType type = record.flags() == PassType.SINGLE_ROUTE.code ? PassType.SINGLE_ROUTE
                : record.flags() == PassType.INTERLINE.code ? PassType.INTERLINE : null;
        if (type == null) {
            anomalies.add(Anomaly.PASS_PRICE_MISMATCH);
            return;
        }
        int route = type == PassType.INTERLINE ? 0 : record.route();
        LocalDate expiry;
        if (record.amount() == 0 && type == card.getTransferPassType()
                && (type == PassType.INTERLINE || Integer.valueOf(route).equals(card.getTransferPassRoute()))
                && claimedExpiry != null && claimedExpiry.equals(card.getTransferPassExpiry())) {
            card.setTransferPassType(null);
            card.setTransferPassRoute(null);
            card.setTransferPassExpiry(null);
            audit.record("CARD_PASS_TRANSFER_DONE", card.getCardId(), type + " đến " + claimedExpiry, true);
            expiry = claimedExpiry;
        } else {
            if (record.amount() == 0 || record.amount() < price(type, route, card)) {
                anomalies.add(Anomaly.PASS_PRICE_MISMATCH);
                return;
            }
            LocalDate start = record.time().toLocalDate();
            if (card.getPassType() == type && card.getPassRoute() == route && card.getPassExpiry() != null
                    && card.getPassExpiry().isAfter(start)) {
                start = card.getPassExpiry();
            }
            LocalDate latest = start.plusDays(MAX_PASS_DAYS);
            expiry = claimedExpiry == null ? start.plusDays(30) : claimedExpiry;
            // With earlier records still missing, a renewal may build on a pass we have not seen yet.
            if (expiry.isAfter(latest) && !anomalies.contains(Anomaly.COUNTER_GAP)) {
                anomalies.add(Anomaly.PASS_PRICE_MISMATCH); // paid for one month, claims more
                expiry = latest;
            }
        }
        if (!transactions.existsByCardIdAndTxTypeAndTxCounterGreaterThan(
                card.getCardId(), TxType.BUY_PASS, record.counter())) {
            card.setPassType(type);
            card.setPassRoute(route);
            card.setPassExpiry(expiry);
        }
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

    private static Set<Anomaly> anomaliesOf(TransactionEntity t) {
        Set<Anomaly> set = EnumSet.noneOf(Anomaly.class);
        if (t.getAnomaly() != null) {
            Arrays.stream(t.getAnomaly().split(",")).map(Anomaly::valueOf).forEach(set::add);
        }
        return set;
    }

    private static void setAnomalies(TransactionEntity t, Set<Anomaly> set) {
        t.setAnomaly(set.isEmpty() ? null : set.stream().map(Enum::name).collect(Collectors.joining(",")));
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
