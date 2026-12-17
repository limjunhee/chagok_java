package com.example.chagok.event.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.example.chagok.event.config.EventProperties;
import com.example.chagok.event.repository.EventRepository;

@Component
public class EventWorker {
    private final EventRepository repository;
    private final EventProperties properties;

    public EventWorker(EventRepository repository, EventProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    // 전용 단일 스케줄러에서 실행합니다. 네트워크 전송은 여기서 하지 않습니다.
    @Scheduled(fixedDelayString = "${app.event.process-interval-ms:1000}", scheduler = "eventWorkerScheduler")
    public void processBatch() {
        for (int count = 0; count < properties.processBatchSize(); count++) {
            if (repository.processNext().isEmpty()) {
                return;
            }
        }
    }
}
