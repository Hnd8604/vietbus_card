package com.buscard.desktop.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.TxType;
import com.buscard.common.CardInfo;
import com.buscard.common.TxRecord;
import com.buscard.desktop.service.TerminalService.TapResult;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hàm hỗ trợ cho các test rút ra từ đặc tả: giờ cố định trong ngày (không phụ thuộc phút của đồng hồ), một tuyến DISTANCE
 * thêm có giá tối đa chặn trần giá theo chặng, và kiểm tra sổ cái tiền.
 */
public abstract class SpecSupport extends DesktopTest {

    /** 10:00 hôm nay: chuyến đi không bao giờ vượt nửa đêm dù build chạy lúc nào. */
    protected static final LocalDateTime AT = TODAY.atTime(10, 0);

    /** Tuyến DISTANCE 99: 4.000 + 3.000 mỗi trạm, trần 15.000; 5 trạm 9901..9905. */
    protected void addCappedRoute() {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("routeId", 99);
        r.put("code", "99");
        r.put("name", "Tuyến 99 thử nghiệm");
        r.put("mode", "DISTANCE");
        r.put("baseFare", 4_000);
        r.put("farePerStation", 3_000);
        r.put("maxFare", 15_000);
        r.put("monthlyPassPrice", 200_000);
        List<Map<String, Object>> st = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            st.add(Map.of("stationId", 9901 + i, "sequenceOrder", i + 1, "name", "Trạm 99-" + (i + 1)));
        }
        r.put("stations", st);
        server.routes.add(r);
        app.routes.refresh();
    }

    protected TapResult in(BusCardClient c, int route, int station, LocalDateTime t) {
        return app.terminal.tapIn(c, route(route), station(route, station), t);
    }

    protected TapResult out(BusCardClient c, int route, int station, LocalDateTime t) {
        return app.terminal.tapOut(c, route(route), station(route, station), t);
    }

    /** Đặc tả 7: lần từ chối không thay đổi gì trên chip và vẫn hiển thị số dư. */
    protected static void assertRefused(TapResult r, CardInfo before, CardInfo after) {
        assertFalse(r.accepted(), r.message());
        assertNotNull(r.balance(), "balance must be shown on refusal: " + r.message());
        assertEquals(before.balance(), r.balance().longValue(), "shown balance: " + r.message());
        assertFalse(r.message() == null || r.message().isBlank(), "a message must be shown");
        assertEquals(0, r.charged());
        assertEquals(before.txCounter(), after.txCounter(), "refused tap must not write the chip: " + r.message());
        assertEquals(before.balance(), after.balance());
        assertEquals(before.onBoard(), after.onBoard());
    }

    /**
     * Bảo toàn tiền cho một thẻ: backend giữ mọi bộ đếm 1..bộ đếm chip, và phát lại chúng
     * (nạp thì cộng, mọi thứ khác thì trừ) cho ra từng balanceAfter đã ký và cuối cùng là số dư chip.
     * Trả về tổng số tiền TOP_UP.
     */
    protected long assertLedger(String cardId, CardInfo chip) {
        Map<Long, TxRecord> byCounter = new java.util.TreeMap<>();
        synchronized (server) {
            server.accepted.values().stream().filter(t -> t.cardId().equals(cardId))
                    .forEach(t -> byCounter.put(t.counter(), t));
        }
        long balance = 0;
        long topUps = 0;
        for (long i = 1; i <= chip.txCounter(); i++) {
            TxRecord t = byCounter.get(i);
            assertNotNull(t, cardId + ": backend is missing counter " + i + " of " + chip.txCounter()
                    + " (have " + byCounter.keySet() + ")");
            if (t.type() == TxType.TOP_UP) {
                balance += t.amount();
                topUps += t.amount();
            } else {
                balance -= t.amount();
            }
            assertEquals(balance, t.balanceAfter(), cardId + ": balance after counter " + i);
        }
        assertEquals(chip.txCounter(), byCounter.size(), cardId + ": backend has records the chip never made");
        assertEquals(chip.balance(), balance, cardId + ": chip balance vs ledger");
        assertEquals(chip.balance(), server.cards.get(cardId).balance, cardId + ": backend balance");
        assertTrue(server.anomalies.keySet().stream().noneMatch(k -> k.startsWith(cardId + "#")),
                cardId + ": anomalies " + server.anomalies);
        return topUps;
    }
}
