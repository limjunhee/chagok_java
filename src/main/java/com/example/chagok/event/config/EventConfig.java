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

    // 하나의 EventWorker 객체가 확보한 신청들을 이 풀에 배정합니다.
    @Bean("eventWorkerExecutor")
    @ConditionalOnMissingBean(name = "eventWorkerExecutor")
    public ThreadPoolTaskExecutor eventWorkerExecutor(EventProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.workerThreads());
        executor.setMaxPoolSize(properties.workerThreads());
        // 완료되는 작업이 다음 작업을 인계하는 구간을 위한 공간입니다. 실제 회원 큐는 저장소에 있습니다.
        executor.setQueueCapacity(properties.workerThreads());
        executor.setThreadNamePrefix("event-worker-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.setAwaitTerminationSeconds(5);
        return executor;
    }

    // 발급/순번 갱신과 무관한 SSE 연결 유지용 타이머입니다.
    @Bean("eventHeartbeatScheduler")
    public ThreadPoolTaskScheduler eventHeartbeatScheduler() {
        return scheduler("event-heartbeat-");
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
