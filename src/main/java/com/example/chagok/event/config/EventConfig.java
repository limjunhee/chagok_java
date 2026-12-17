package com.example.chagok.event.config;

import java.time.Clock;
import java.util.concurrent.ThreadPoolExecutor;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
@EnableConfigurationProperties(EventProperties.class)
public class EventConfig {

    // 전용 스케줄러 추가 후에도 기존의 무지정 @Scheduled 작업에 기본 스케줄러를 제공합니다.
    @Bean("taskScheduler")
    @ConditionalOnMissingBean(name = "taskScheduler")
    public ThreadPoolTaskScheduler taskScheduler() {
        return scheduler("chagok-scheduled-");
    }

    @Bean("eventClock")
    public Clock eventClock() {
        return Clock.systemUTC();
    }

    // 발급 작업은 한 스레드에서 순서대로 처리합니다.
    @Bean("eventWorkerScheduler")
    public ThreadPoolTaskScheduler eventWorkerScheduler() {
        return scheduler("event-worker-");
    }

    // 순번 집계가 기존 회원 정리·관리자 SSE 스케줄러를 막지 않게 분리합니다.
    @Bean("eventStreamScheduler")
    public ThreadPoolTaskScheduler eventStreamScheduler() {
        return scheduler("event-stream-tick-");
    }

    // 실제 네트워크 전송은 발급 작업 및 순번 집계와 별도로 실행합니다.
    @Bean("eventSseExecutor")
    public ThreadPoolTaskExecutor eventSseExecutor(EventProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(properties.queueCapacity());
        executor.setThreadNamePrefix("event-sse-send-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(false);
        return executor;
    }

    private ThreadPoolTaskScheduler scheduler(String prefix) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix(prefix);
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        return scheduler;
    }
}
