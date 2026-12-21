package com.example.chagok.event.service;

import java.util.HashSet;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Component;

import com.example.chagok.event.config.EventProperties;
import com.example.chagok.event.repository.EventRepository;
import com.example.chagok.event.repository.EventRepository.WorkItem;

import jakarta.annotation.PreDestroy;

@Component
public class EventWorker {
    private static final Logger log = LoggerFactory.getLogger(EventWorker.class);
    private final EventRepository repository;
    private final EventProperties properties;
    private final TaskExecutor executor;
    private final EventStreamService streams;
    private final Object dispatchLock = new Object();
    private final Set<Job> jobs = new HashSet<>();
    private volatile boolean closed;

    public EventWorker(EventRepository repository, EventProperties properties,
            @Qualifier("eventWorkerExecutor") TaskExecutor executor, EventStreamService streams) {
        this.repository = repository;
        this.properties = properties;
        this.executor = executor;
        this.streams = streams;
    }

    public boolean signal() {
        synchronized (dispatchLock) {
            if (closed) return false;
            while (jobs.size() < properties.workerThreads()) {
                // 확보 순서는 한 잠금 안에서 FIFO로 정합니다. 완료 순서는 달라도 됩니다.
                var next = repository.reserveNext();
                if (next.isEmpty()) return true;
                Job job = new Job(next.get());
                jobs.add(job);
                try {
                    executor.execute(() -> run(job));
                } catch (TaskRejectedException error) {
                    jobs.remove(job);
                    repository.releaseReservation(job.item);
                    log.warn("이벤트 발급 풀이 새 작업을 받지 못했습니다.");
                    return false;
                }
            }
            return true;
        }
    }

    private void run(Job job) {
        job.thread = Thread.currentThread();
        try {
            if (!closed && repository.awaitReady(job.item, properties.demoProcessingMs())
                    && repository.processNext(job.item).isPresent()) {
                streams.publish();
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException error) {
            log.error("이벤트 발급 처리 중 오류가 발생했습니다.", error);
        } finally {
            // 정상 발급/취소/회차 변경이면 이미 해제되어 있어 아무것도 바꾸지 않습니다.
            repository.releaseReservation(job.item);
            job.thread = null;
            synchronized (dispatchLock) {
                jobs.remove(job);
                if (!closed) signal();
            }
        }
    }

    @PreDestroy
    public void close() {
        synchronized (dispatchLock) {
            closed = true;
            for (Job job : jobs) {
                repository.releaseReservation(job.item);
                if (job.thread != null) job.thread.interrupt();
            }
        }
    }

    private static final class Job {
        private final WorkItem item;
        private volatile Thread thread;
        private Job(WorkItem item) { this.item = item; }
    }
}
