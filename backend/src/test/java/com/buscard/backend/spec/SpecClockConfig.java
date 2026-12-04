package com.buscard.backend.spec;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Thay đồng hồ ứng dụng chỉ trong các context test đặc tả (bị loại khỏi component scan). */
@TestConfiguration(proxyBeanMethods = false)
public class SpecClockConfig {

    @Bean
    @Primary
    MutableClock specTestClock() {
        return new MutableClock();
    }
}
