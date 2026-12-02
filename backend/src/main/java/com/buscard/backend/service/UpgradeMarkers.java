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
 * Remembers when this database first ran with each check, i.e. the upgrade time of an older database. Data from
 * before a check existed is not judged by it.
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

    /** Card clocks have minute precision, so the minute of the upgrade itself counts as after it. */
    public boolean before(String name, LocalDateTime cardTime) {
        return cardTime.isBefore(LocalDateTime.ofInstant(since(name), clock.getZone()).truncatedTo(ChronoUnit.MINUTES));
    }
}
