package com.buscard.backend.service;

import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.SystemSettingEntity;
import com.buscard.backend.domain.TopUpVoucherEntity;
import com.buscard.backend.domain.TopUpVoucherEntity.Status;
import com.buscard.backend.repo.SystemSettingRepository;
import com.buscard.backend.repo.TopUpVoucherRepository;
import com.buscard.common.TxRecord;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Service;

/**
 * Ties every TOP_UP record to a signature the issuer gave out. All calls happen while the card row is locked, so
 * signing and posting for one card cannot interleave.
 */
@Service
public class TopUpVoucherService implements SmartInitializingSingleton {

    enum Match {
        TOP_UP, TRANSFER, EXEMPT, NONE
    }

    private static final String VOUCHERS_SINCE = "top_up_vouchers_since";

    private final TopUpVoucherRepository vouchers;
    private final SystemSettingRepository settings;
    private final Clock clock;

    private Instant since;

    public TopUpVoucherService(TopUpVoucherRepository vouchers, SystemSettingRepository settings, Clock clock) {
        this.vouchers = vouchers;
        this.settings = settings;
        this.clock = clock;
    }

    /** Remembers when this database first ran with vouchers, i.e. the upgrade time of an older database. */
    @Override
    public void afterSingletonsInstantiated() {
        since = settings.findById(VOUCHERS_SINCE)
                .map(s -> Instant.parse(s.getValue()))
                .orElseGet(() -> {
                    Instant now = clock.instant();
                    settings.save(new SystemSettingEntity(VOUCHERS_SINCE, now.toString()));
                    return now;
                });
    }

    void issue(String cardId, long amount, LocalDateTime payloadTime, boolean transfer) {
        vouchers.save(new TopUpVoucherEntity(cardId, amount, payloadTime, transfer, clock.instant()));
    }

    /** Uses up the voucher behind a TOP_UP record. One accepted transfer voids the card's other transfer vouchers. */
    Match redeem(CardEntity card, TxRecord record) {
        List<TopUpVoucherEntity> matching =
                vouchers.findMatching(card.getCardId(), record.amount(), record.time());
        for (TopUpVoucherEntity v : matching) {
            if (v.getStatus() == Status.UNUSED) {
                v.use(record.counter());
                if (v.isTransfer()) {
                    vouchers.voidUnusedTransfers(card.getCardId());
                    return Match.TRANSFER;
                }
                return Match.TOP_UP;
            }
        }
        // A used or void voucher means it was signed after the upgrade, whatever date the payload carried.
        return matching.isEmpty() && predatesVouchers(card, record) ? Match.EXEMPT : Match.NONE;
    }

    /** Called when the amount to transfer moves on to yet another card. */
    void voidTransfers(String cardId) {
        vouchers.voidUnusedTransfers(cardId);
    }

    /** Card clocks have minute precision, so the minute of the upgrade itself is not exempt. */
    private boolean predatesVouchers(CardEntity card, TxRecord record) {
        LocalDateTime upgrade = LocalDateTime.ofInstant(since, clock.getZone()).truncatedTo(ChronoUnit.MINUTES);
        return card.getIssuedAt().isBefore(since) && record.time().isBefore(upgrade);
    }
}
