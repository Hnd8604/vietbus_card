package com.buscard.backend.service;

import com.buscard.backend.domain.TransactionEntity;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Thời điểm một bản ghi được đối soát. Thời gian trong bản ghi là lời khai của máy, nên không thể xét một bản ghi
 * sớm hơn các bản ghi thẻ tạo trước nó: thời điểm đối soát là giá trị muộn hơn giữa thời gian của chính nó và
 * thời gian muộn nhất của các bản ghi đã nhận có bộ đếm nhỏ hơn. Một bản ghi nhỏ hơn chỉ được tính tối đa đến lúc backend
 * nhận nó (cộng sai số đồng hồ), nên bản ghi ghi ngày ở tương lai không kéo theo các bản ghi sau nó.
 */
final class ReconTime {

    /** Bản ghi cũ hơn thời điểm đối soát của nó quá mức này bị gắn cờ {@code TIME_REGRESSION}. */
    static final Duration REGRESSION_LIMIT = Duration.ofHours(24);
    static final Duration CLOCK_TOLERANCE = Duration.ofMinutes(5);

    private ReconTime() {
    }

    /** @param inCounterOrder mọi bản ghi của một thẻ, theo bộ đếm */
    static Map<Long, LocalDateTime> byCounter(List<TransactionEntity> inCounterOrder, ZoneId zone) {
        Map<Long, LocalDateTime> prior = priorByCounter(inCounterOrder, zone);
        Map<Long, LocalDateTime> result = new HashMap<>();
        for (TransactionEntity t : inCounterOrder) {
            LocalDateTime latest = prior.get(t.getTxCounter());
            LocalDateTime own = t.getTxTime();
            result.put(t.getTxCounter(), latest != null && latest.isAfter(own) ? latest : own);
        }
        return result;
    }

    /**
     * Thời gian đáng tin muộn nhất của các bản ghi đã nhận có bộ đếm nhỏ hơn, theo bộ đếm; không có với bản ghi
     * không có bản ghi nào trước nó. Thời điểm đối soát của một bản ghi là giá trị muộn hơn giữa giá trị này và thời gian của chính nó.
     *
     * @param inCounterOrder mọi bản ghi của một thẻ, theo bộ đếm
     */
    static Map<Long, LocalDateTime> priorByCounter(List<TransactionEntity> inCounterOrder, ZoneId zone) {
        Map<Long, LocalDateTime> result = new HashMap<>();
        LocalDateTime latest = null;
        for (TransactionEntity t : inCounterOrder) {
            if (latest != null) {
                result.put(t.getTxCounter(), latest);
            }
            LocalDateTime own = t.getTxTime();
            LocalDateTime received = LocalDateTime.ofInstant(t.getRecordedAt().plus(CLOCK_TOLERANCE), zone);
            LocalDateTime credible = own.isAfter(received) ? received : own;
            if (latest == null || credible.isAfter(latest)) {
                latest = credible;
            }
        }
        return result;
    }

    /** True nếu bản ghi ghi ngày {@code time} và được đối soát lúc {@code recon} bị lùi ngày quá xa. */
    static boolean regressed(LocalDateTime time, LocalDateTime recon) {
        return time.plus(REGRESSION_LIMIT).isBefore(recon);
    }

    static boolean regressed(TransactionEntity t, LocalDateTime recon) {
        return regressed(t.getTxTime(), recon);
    }
}
