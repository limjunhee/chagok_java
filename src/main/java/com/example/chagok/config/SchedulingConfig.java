package com.example.chagok.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

// @Scheduled 메서드를 실행하도록 스케줄링 기능을 켬
// (탈퇴 회원 정리, 이후 SSE 하트비트 등에서 사용)
@Configuration
@EnableScheduling
public class SchedulingConfig {

    // 주간 보고서 메일 전용: 보내는 데 오래 걸려도 알림 하트비트 같은 다른 예약 작업이 밀리지 않게 따로 둠
    @Bean
    public ThreadPoolTaskScheduler reportMailScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler(); // 스레드 1개
        scheduler.setThreadNamePrefix("report-mail-");
        return scheduler;
    }
}