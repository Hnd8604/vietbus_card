package com.buscard.backend.spec;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Replaces the application clock in the spec-test contexts only (excluded from component scanning). */
@TestConfiguration(proxyBeanMethods = false)
public class SpecClockConfig {

    @Bean
    @Primary
    MutableClock specTestClock() {
        return new MutableClock();
    }
}
