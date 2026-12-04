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
 * Gắn mỗi bản ghi TOP_UP và BUY_PASS với một chữ ký bên phát hành đã cấp. Mọi lời gọi diễn ra khi dòng thẻ đang bị
 * khóa, nên việc ký và gửi bản ghi cho cùng một thẻ không thể xen kẽ nhau.
 */
@Service
public class TopUpVoucherService {

    enum Match {
        PAID, TRANSFER, EXEMPT, NONE
    }

    /** Kết quả, và với vé tháng là phiếu mà vé tháng nhận hạn dùng đã ký của nó. */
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

    /** Dùng hết phiếu đứng sau một bản ghi TOP_UP. Một khoản chuyển được chấp nhận sẽ hủy các phiếu chuyển khác của thẻ. */
    Match redeem(CardEntity card, TxRecord record) {
        return redeem(card, record, vouchers.findMatching(card.getCardId(), record.amount(), record.time()),
                Kind.TOP_UP, UpgradeMarkers.TOP_UP_VOUCHERS).match();
    }

    /** Tương tự với bản ghi BUY_PASS, khớp theo giá, phút, loại đã ký và tuyến. */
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
        // Phiếu đã dùng hoặc đã hủy nghĩa là nó được ký sau khi nâng cấp, bất kể payload mang ngày nào.
        boolean exempt = matching.isEmpty() && card.getIssuedAt().isBefore(markers.since(marker))
                && markers.before(marker, record.time());
        return new Redemption(exempt ? Match.EXEMPT : Match.NONE, null);
    }

    /** Gọi khi khoản nợ được chuyển tiếp sang một thẻ khác nữa. */
    void voidTransfers(String cardId) {
        vouchers.voidUnusedTransfers(cardId, Kind.TOP_UP);
        vouchers.voidUnusedTransfers(cardId, Kind.BUY_PASS);
    }
}
