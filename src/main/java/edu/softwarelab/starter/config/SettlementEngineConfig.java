package edu.softwarelab.starter.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.random.RandomGenerator;

@Configuration
public class SettlementEngineConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public RandomGenerator settlementRandom() {
        // SecureRandom در java.base موجود است و در ایمیج‌های JRE بدون ماژول jdk.random هم خطا نمی‌دهد.
        return new SecureRandom();
    }
}
