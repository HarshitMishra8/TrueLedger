package com.trueledger.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on {@code @Scheduled} jobs (idempotency cleanup now, reconciliation in M9).
 * Jobs that must run on only ONE instance will need a distributed lock (ShedLock); out of scope.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {
}
