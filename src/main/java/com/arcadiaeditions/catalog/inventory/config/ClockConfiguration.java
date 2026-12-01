package com.arcadiaeditions.catalog.inventory.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** Source of "now" for timestamps the services set. The test profile supplies a fixed clock. */
@Configuration
public class ClockConfiguration {

    @Bean
    @Profile("!" + Constants.SPRING_PROFILE_TEST)
    public Clock clock() {
        return Clock.systemUTC();
    }
}
