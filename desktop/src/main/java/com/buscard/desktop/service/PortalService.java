package com.buscard.desktop.service;

import com.buscard.desktop.net.Api.Page;
import com.buscard.desktop.net.Api.PortalCard;
import com.buscard.desktop.net.Api.PortalMe;
import com.buscard.desktop.net.Api.PortalTx;
import com.buscard.desktop.net.Api.Trip;
import com.buscard.desktop.net.BackendClient;

/**
 * Cổng hành khách: xem thẻ, số dư đã đối soát, lịch sử và tự báo mất. Không có thao tác nào đổi số dư hay mua vé,
 * vì những việc đó phải có thẻ và PIN tại máy bán vé.
 */
public class PortalService {

    private final BackendClient backend;

    public PortalService(BackendClient backend) {
        this.backend = backend;
    }

    public PortalMe overview() {
        return backend.portalMe();
    }

    public Page<PortalTx> transactions(String cardId, int page, int size) {
        return backend.portalTransactions(cardId, page, size);
    }

    public Page<Trip> trips(String cardId, int page, int size) {
        return backend.portalTrips(cardId, page, size);
    }

    /** Xác nhận bằng mật khẩu tài khoản; thẻ bị khóa và vào danh sách đen ngay. */
    public PortalCard reportLost(PortalCard card, String password, String reason) {
        if (card == null) {
            throw new ServiceException("Hãy chọn thẻ cần báo mất");
        }
        if (!card.canReportLost()) {
            throw new ServiceException("Thẻ " + card.cardId() + " đang " + Labels.code(card.status())
                    + ", không cần báo mất");
        }
        if (password == null || password.isEmpty()) {
            throw new ServiceException("Vui lòng nhập mật khẩu tài khoản để xác nhận");
        }
        String why = reason == null ? "" : reason.trim();
        if (why.length() > 150) {
            throw new ServiceException("Lý do tối đa 150 ký tự");
        }
        return backend.portalReportLost(card.cardId(), password, why.isEmpty() ? null : why);
    }

    /** Dòng mô tả số dư cho hành khách: số dư đã đối soát kèm thời điểm. */
    public static String balanceNote(PortalCard card) {
        return card.balanceAsOf() == null ? "Chưa có giao dịch nào được đồng bộ"
                : "Theo giao dịch đồng bộ gần nhất lúc " + Labels.time(card.balanceAsOf())
                        + "; các lượt quẹt chưa đồng bộ chưa được tính";
    }
}
