package com.example.chagok.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

// @Scheduled 메서드를 실행하도록 스케줄링 기능을 켬
// (탈퇴 회원 정리, 이후 SSE 하트비트 등에서 사용)
@Configuration
@EnableScheduling
public class SchedulingConfig {
}