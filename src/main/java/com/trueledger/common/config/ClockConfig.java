package com.trueledger.common.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * A single source of "now" for the whole application.
 *
 * <p>Services ask the injected {@link Clock} for the time instead of calling
 * {@code Instant.now()}, so tests can substitute a fixed clock and assert exact timestamps.
 * UTC because timestamps are stored as TIMESTAMPTZ; time zones are a presentation concern.
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
