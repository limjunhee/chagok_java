package com.example.chagok.event.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.example.chagok.event.config.EventProperties;
import com.example.chagok.event.model.EventEndReason;
import com.example.chagok.event.model.EventOperationException;
import com.example.chagok.event.model.EventOperationException.Reason;
import com.example.chagok.event.model.EventStatus;
import com.example.chagok.event.model.QueueStatus;
import com.example.chagok.event.model.dto.QueueResponse;
import com.example.chagok.event.repository.EventRepository.JoinResult;
import com.example.chagok.event.service.EventWorker;

@Timeout(15)
class InMemoryEventRepositoryTest {

    @Test
    void rejectsJoiningBeforeStart() {
        var repository = repository(10);
        assertThat(repository.getEvent().status()).isEqualTo(EventStatus.READY);
        assertThatThrownBy(() -> repository.join(1)).isInstanceOfSatisfying(EventOperationException.class,
                error -> assertThat(error.reason()).isEqualTo(Reason.NOT_OPEN));
    }

    @Test
    void concurrentDuplicateRequestsCreateOnlyOneEntry() throws Exception {
        var repository = repository(1000);
        repository.start("중복 접수", 100);
        List<Callable<JoinResult>> requests = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            requests.add(() -> repository.join(1));
        }
        List<JoinResult> results = concurrently(requests);
        assertThat(results.stream().filter(JoinResult::newlyQueued)).hasSize(1);
        assertThat(results).allSatisfy(result -> assertThat(result.status().ticketNumber()).isEqualTo(1L));
        assertThat(repository.getEvent().waitingCount()).isEqualTo(1);
        repository.processNext();
        assertThat(repository.join(1).newlyQueued()).isFalse();
        assertThat(repository.getEvent().issuedQuantity()).isEqualTo(1);
    }

    @Test
    void concurrentJoinAndIssueRequestsNeverOversellAndKeepAcceptedOrder() throws Exception {
        var repository = repository(1000);
        repository.start("선착순", 100);
        List<Callable<JoinResult>> joins = new ArrayList<>();
        for (long memberId = 1; memberId <= 500; memberId++) {
            long id = memberId;
            joins.add(() -> repository.join(id));
        }
        List<JoinResult> accepted = concurrently(joins);
        assertThat(accepted).allSatisfy(result -> assertThat(result.newlyQueued()).isTrue());

        List<Callable<Optional<QueueResponse>>> processing = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            processing.add(repository::processNext);
        }
        List<QueueResponse> issued = concurrently(processing).stream().flatMap(Optional::stream).toList();
        assertThat(issued).hasSize(100);
        assertThat(issued.stream().map(QueueResponse::ticketNumber))
                .containsExactlyInAnyOrderElementsOf(LongStream.rangeClosed(1, 100).boxed().toList());
        assertThat(issued.stream().map(QueueResponse::couponCode).distinct()).hasSize(100);
        assertThat(repository.getEvent().status()).isEqualTo(EventStatus.ENDED);
        assertThat(repository.getEvent().endReason()).isEqualTo(EventEndReason.SOLD_OUT);
        assertThat(repository.getEvent().remainingQuantity()).isZero();
        assertThat(repository.getEvent().waitingCount()).isZero();
        long soldOut = accepted.stream().map(result -> repository.getStatus(result.status().memberId()))
                .filter(status -> status.status() == QueueStatus.SOLD_OUT).count();
        assertThat(soldOut).isEqualTo(400);
    }

    @Test
    void cancellingInTheMiddleUpdatesPositionAndRejoinGoesToTheBack() {
        var repository = repository(10);
        repository.start("대기 취소", 10);
        for (long id = 1; id <= 5; id++) {
            repository.join(id);
        }
        assertThat(repository.cancel(3).status()).isEqualTo(QueueStatus.CANCELLED);
        assertThat(repository.getStatus(4).ticketNumber()).isEqualTo(4);
        assertThat(repository.getStatus(4).position()).isEqualTo(3);
        assertThat(repository.getStatus(4).aheadCount()).isEqualTo(2);
        var rejoined = repository.join(3);
        assertThat(rejoined.newlyQueued()).isTrue();
        assertThat(rejoined.status().ticketNumber()).isEqualTo(6);
        assertThat(rejoined.status().position()).isEqualTo(5);
        assertThat(repository.getStatuses(List.of(4L, 3L)).get(4L).position()).isEqualTo(3);
    }

    @Test
    void fullQueueRejectsImmediatelyWithoutGhostEntryOrLostSequence() {
        var repository = repository(2);
        repository.start("정원", 10);
        repository.join(1);
        repository.join(2);
        assertThatThrownBy(() -> repository.join(3)).isInstanceOfSatisfying(EventOperationException.class,
                error -> assertThat(error.reason()).isEqualTo(Reason.QUEUE_FULL));
        assertThat(repository.getStatus(3).status()).isEqualTo(QueueStatus.NOT_JOINED);
        repository.cancel(1);
        assertThat(repository.join(3).status().ticketNumber()).isEqualTo(3);
    }

    @Test
    void duplicateStartDoesNotResetAnOpenEventAndEndedStartCreatesNewRound() {
        var repository = repository(10);
        var started = repository.start("첫 회차", 10);
        repository.join(1);
        var repeated = repository.start("바뀌면 안 됨", 99);
        assertThat(repeated.eventId()).isEqualTo(started.eventId());
        assertThat(repeated.totalQuantity()).isEqualTo(10);
        assertThat(repeated.waitingCount()).isEqualTo(1);
        repository.end();
        var next = repository.start("다음 회차", 5);
        assertThat(next.eventId()).isNotEqualTo(started.eventId());
        assertThat(next.revision()).isGreaterThan(repeated.revision());
        assertThat(repository.getStatus(1).status()).isEqualTo(QueueStatus.NOT_JOINED);
    }

    @Test
    void manualEndPreservesIssuedCouponsAndFinishesRemainingApplicants() {
        var repository = repository(10);
        repository.start("수동 종료", 10);
        repository.join(1);
        repository.join(2);
        repository.processNext();
        var ended = repository.end();
        assertThat(ended.endReason()).isEqualTo(EventEndReason.MANUAL);
        assertThat(ended.issuedQuantity()).isEqualTo(1);
        assertThat(ended.waitingCount()).isZero();
        assertThat(repository.getStatus(1).status()).isEqualTo(QueueStatus.ISSUED);
        assertThat(repository.getStatus(2).status()).isEqualTo(QueueStatus.EVENT_ENDED);
        assertThat(repository.processNext()).isEmpty();
        assertThat(repository.end()).isEqualTo(ended);
    }

    @Test
    void cancelAndIssueRaceHasOnlyOneWinner() throws Exception {
        var repository = repository(10);
        repository.start("취소 경합", 1);
        repository.join(1);
        List<Callable<Object>> operations = List.of(
                () -> {
                    try {
                        return repository.cancel(1);
                    } catch (EventOperationException error) {
                        assertThat(error.reason()).isEqualTo(Reason.ALREADY_ISSUED);
                        return error.reason();
                    }
                },
                repository::processNext);
        concurrently(operations);
        var status = repository.getStatus(1);
        assertThat(status.status()).isIn(QueueStatus.CANCELLED, QueueStatus.ISSUED);
        assertThat(repository.getEvent().waitingCount()).isZero();
        assertThat(repository.getEvent().issuedQuantity()).isEqualTo(status.status() == QueueStatus.ISSUED ? 1 : 0);
    }

    @Test
    void issuedCouponCannotBeCancelledOrIssuedTwice() {
        var repository = repository(10);
        repository.start("발급 완료", 1);
        repository.join(1);
        var issued = repository.processNext().orElseThrow();
        assertThatThrownBy(() -> repository.cancel(1)).isInstanceOfSatisfying(EventOperationException.class,
                error -> assertThat(error.reason()).isEqualTo(Reason.ALREADY_ISSUED));
        assertThat(repository.join(1).status().couponCode()).isEqualTo(issued.couponCode());
        assertThat(repository.getEvent().issuedQuantity()).isEqualTo(1);
    }

    @Test
    void workerRespectsConfiguredBatchSize() {
        EventProperties properties = properties(10, 2);
        var repository = new InMemoryEventRepository(properties, Clock.systemUTC());
        repository.start("처리 한도", 10);
        for (long id = 1; id <= 5; id++) {
            repository.join(id);
        }
        new EventWorker(repository, properties).processBatch();
        assertThat(repository.getEvent().issuedQuantity()).isEqualTo(2);
        assertThat(repository.getEvent().waitingCount()).isEqualTo(3);
    }

    private InMemoryEventRepository repository(int capacity) {
        return new InMemoryEventRepository(properties(capacity, 5),
                Clock.fixed(Instant.parse("2026-12-16T00:00:00Z"), ZoneOffset.UTC));
    }

    private EventProperties properties(int capacity, int batchSize) {
        return new EventProperties("테스트", 100, capacity, batchSize, 1000, 1000, 60000, 15000, 3);
    }

    private <T> List<T> concurrently(List<Callable<T>> operations) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(16)) {
            var futures = operations.stream().map(operation -> executor.submit(() -> {
                start.await();
                return operation.call();
            })).toList();
            start.countDown();
            List<T> results = new ArrayList<>();
            for (var future : futures) {
                results.add(future.get(5, TimeUnit.SECONDS));
            }
            return results;
        }
    }
}
