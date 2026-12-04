package com.buscard.backend.service;

import com.buscard.backend.domain.SystemSettingEntity;
import com.buscard.backend.repo.SystemSettingRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Ghi nhớ lần đầu cơ sở dữ liệu này chạy với mỗi bước kiểm tra, tức thời điểm nâng cấp của cơ sở dữ liệu cũ. Dữ liệu từ
 * trước khi có một bước kiểm tra không bị xét theo nó.
 */
@Component
public class UpgradeMarkers implements SmartInitializingSingleton {

    public static final String TOP_UP_VOUCHERS = "top_up_vouchers_since";
    public static final String PASS_VOUCHERS = "pass_vouchers_since";
    public static final String FARE_CHECKS = "fare_checks_since";

    private final SystemSettingRepository settings;
    private final Clock clock;
    private final Map<String, Instant> since = new HashMap<>();

    public UpgradeMarkers(SystemSettingRepository settings, Clock clock) {
        this.settings = settings;
        this.clock = clock;
    }

    @Override
    public void afterSingletonsInstantiated() {
        for (String name : new String[] {TOP_UP_VOUCHERS, PASS_VOUCHERS, FARE_CHECKS}) {
            since.put(name, settings.findById(name)
                    .map(s -> Instant.parse(s.getValue()))
                    .orElseGet(() -> {
                        Instant now = clock.instant();
                        settings.save(new SystemSettingEntity(name, now.toString()));
                        return now;
                    }));
        }
    }

    public Instant since(String name) {
        return since.get(name);
    }

    /** Đồng hồ thẻ chính xác đến phút, nên chính phút nâng cấp được tính là sau nâng cấp. */
    public boolean before(String name, LocalDateTime cardTime) {
        return cardTime.isBefore(LocalDateTime.ofInstant(since(name), clock.getZone()).truncatedTo(ChronoUnit.MINUTES));
    }
}
