package com.example.chagok.admin.config;

import java.time.Clock;
import java.time.ZoneId;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

@Configuration
public class WookAdminConfig {

    public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Bean("wookClock")
    @Primary
    public Clock wookClock() {
        return Clock.system(SEOUL);
    }
}
