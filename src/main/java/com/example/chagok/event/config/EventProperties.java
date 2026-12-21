package com.example.chagok.event.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.event")
public record EventProperties(
        @DefaultValue("차곡 테스트 쿠폰") String defaultName,
        @DefaultValue("3") int defaultQuantity,
        @DefaultValue("1000") int queueCapacity,
        @DefaultValue("3") int workerThreads,
        @DefaultValue("0") long demoProcessingMs,
        @DefaultValue("1800000") long sseTimeoutMs,
        @DefaultValue("15000") long sseHeartbeatMs,
        @DefaultValue("3") int maxConnectionsPerMember) {

    public EventProperties {
        if (defaultName == null || defaultName.isBlank() || defaultName.length() > 100) {
            throw new IllegalArgumentException("이벤트 기본 이름은 1~100자여야 합니다.");
        }
        if (defaultQuantity < 1 || defaultQuantity > 100_000 || queueCapacity < 1 || workerThreads < 1
                || demoProcessingMs < 0 || demoProcessingMs > 60000
                || sseTimeoutMs < 1 || sseHeartbeatMs < 1 || maxConnectionsPerMember < 1) {
            throw new IllegalArgumentException("이벤트 수량은 1~100000, 시연 처리 시간은 0~60000ms, 스레드 수·대기열·연결 설정은 양수여야 합니다.");
        }
    }
}
