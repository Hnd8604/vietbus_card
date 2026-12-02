package com.buscard.backend.service;

import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.TopUpVoucherEntity;
import com.buscard.backend.domain.TopUpVoucherEntity.Kind;
import com.buscard.backend.domain.TopUpVoucherEntity.Status;
import com.buscard.backend.repo.TopUpVoucherRepository;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.TxRecord;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Ties every TOP_UP and BUY_PASS record to a signature the issuer gave out. All calls happen while the card row is
 * locked, so signing and posting for one card cannot interleave.
 */
@Service
public class TopUpVoucherService {

    enum Match {
        PAID, TRANSFER, EXEMPT, NONE
    }

    /** The outcome, and for a pass the voucher whose signed expiry the pass gets. */
    record Redemption(Match match, TopUpVoucherEntity voucher) {
    }

    private final TopUpVoucherRepository vouchers;
    private final UpgradeMarkers markers;
    private final Clock clock;

    public TopUpVoucherService(TopUpVoucherRepository vouchers, UpgradeMarkers markers, Clock clock) {
        this.vouchers = vouchers;
        this.markers = markers;
        this.clock = clock;
    }

    void issue(String cardId, long amount, LocalDateTime payloadTime, boolean transfer) {
        vouchers.save(new TopUpVoucherEntity(cardId, amount, payloadTime, transfer, clock.instant()));
    }

    void issuePass(String cardId, long price, LocalDateTime payloadTime, boolean transfer, PassType type, int route,
                   LocalDate expiry) {
        vouchers.save(new TopUpVoucherEntity(cardId, price, payloadTime, transfer, type, route, expiry,
                clock.instant()));
    }

    /** Uses up the voucher behind a TOP_UP record. One accepted transfer voids the card's other transfer vouchers. */
    Match redeem(CardEntity card, TxRecord record) {
        return redeem(card, record, vouchers.findMatching(card.getCardId(), record.amount(), record.time()),
                Kind.TOP_UP, UpgradeMarkers.TOP_UP_VOUCHERS).match();
    }

    /** The same for a BUY_PASS record, matched on price, minute, signed type and route. */
    Redemption redeemPass(CardEntity card, TxRecord record) {
        PassType type = record.purchasedPassType();
        List<TopUpVoucherEntity> matching = type == null ? List.of()
                : vouchers.findMatchingPass(card.getCardId(), record.amount(), record.time(), type, record.route());
        return redeem(card, record, matching, Kind.BUY_PASS, UpgradeMarkers.PASS_VOUCHERS);
    }

    private Redemption redeem(CardEntity card, TxRecord record, List<TopUpVoucherEntity> matching, Kind kind,
                              String marker) {
        for (TopUpVoucherEntity v : matching) {
            if (v.getStatus() == Status.UNUSED) {
                v.use(record.counter());
                if (v.isTransfer()) {
                    vouchers.voidUnusedTransfers(card.getCardId(), kind);
                    return new Redemption(Match.TRANSFER, v);
                }
                return new Redemption(Match.PAID, v);
            }
        }
        // A used or void voucher means it was signed after the upgrade, whatever date the payload carried.
        boolean exempt = matching.isEmpty() && card.getIssuedAt().isBefore(markers.since(marker))
                && markers.before(marker, record.time());
        return new Redemption(exempt ? Match.EXEMPT : Match.NONE, null);
    }

    /** Called when what is owed moves on to yet another card. */
    void voidTransfers(String cardId) {
        vouchers.voidUnusedTransfers(cardId, Kind.TOP_UP);
        vouchers.voidUnusedTransfers(cardId, Kind.BUY_PASS);
    }
}
