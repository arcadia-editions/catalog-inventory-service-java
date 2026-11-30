package com.arcadiaeditions.catalog.inventory.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Fixed clock for Spring tests on the {@code test} profile. Same clock as {@link TestClock#FIXED}. In-memory service
 * tests do not boot Spring; {@link ServicesInMemoryConfig} passes that clock into the services.
 */
@Configuration
@Profile(Constants.SPRING_PROFILE_TEST)
public class TestClockConfiguration {

    @Bean
    public Clock clock() {
        return TestClock.FIXED;
    }
}
