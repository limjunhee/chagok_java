package com.example.chagok.report.service;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.report.model.dto.WeeklyStatsDto;
import com.example.chagok.report.model.dto.WeeklyStatsDto.BusyTime;
import com.example.chagok.report.model.dto.WeeklyStatsDto.Compare;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;

// 주간 리포트용 숫자 집계 (조회만)
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class WeeklyStatsService {

    private final AccessChecker accessChecker;
    private final EntityManager entityManager;

    // 이번 주: 월요일 00:00 ~ 지금 (대시보드 카드)
    public WeeklyStatsDto getWeeklyStats(LoginUser loginUser) {
            LocalDateTime now = now();
            return collect(loginUser, mondayOf(now.toLocalDate()), now);
    }

    // 끝난 주: 월요일 00:00 ~ 다음 월요일 00:00 (PDF 보고서)
    public WeeklyStatsDto getWeeklyStats(LoginUser loginUser, LocalDate week) {
            LocalDateTime from = mondayOf(week);
            LocalDateTime to = from.plusWeeks(1);
            if (to.isAfter(now())) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "아직 끝나지 않은 주는 보고서를 만들 수 없습니다.");
            }
            return collect(loginUser, from, to);
    }

    private LocalDateTime now() {
            return LocalDateTime.now(ZoneId.of("Asia/Seoul")).truncatedTo(ChronoUnit.SECONDS);
    }

    // 그 날짜가 속한 주의 월요일 00:00
    private LocalDateTime mondayOf(LocalDate date) {
            return date.with(DayOfWeek.MONDAY).atStartOfDay();
    }

    // from 이상 to 미만을 집계하고, 일주일 전 같은 기간과 비교
    private WeeklyStatsDto collect(LoginUser loginUser, LocalDateTime from, LocalDateTime to) {
        BranchEntity branch = accessChecker.findAdmin(loginUser).getBranch(); // 회원이면 403
        Long branchId = branch.getBranchId();

        // [1] 비교할 기간: 지난주도 같은 길이만큼
        LocalDateTime lastFrom = from.minusWeeks(1); // 지난 주 월요일 00:00
        LocalDateTime lastTo = to.minusWeeks(1);     // 지난 주 같은 요일, 시각(공평한 비교를 위한 시작점 지정)

        // [2] 입차·출차 수를 이번 주와 지난주로 비교
        Compare entries = Compare.of(
                // >= from : 시작 시점을 포함
                // < : to : 끝 시점을 제외 -> 경계 기록을 두 번 세지 않는다
                count("r.entryTime >= :from and r.entryTime < :to", branchId, from, to),
                count("r.entryTime >= :from and r.entryTime < :to", branchId, lastFrom, lastTo));
        Compare exits = Compare.of(
                count("r.exitTime >= :from and r.exitTime < :to", branchId, from, to),
                count("r.exitTime >= :from and r.exitTime < :to", branchId, lastFrom, lastTo));

        // [3] 입차가 가장 많은 시간대 (시간별로 묶어 세고 1등만)
        List<Object[]> peak = entityManager.createQuery("""
                select extract(hour from r.entryTime), count(r)
                from ParkingRecordEntity r
                where r.branch.branchId = :branchId
                  and r.entryTime >= :from and r.entryTime < :to
                group by extract(hour from r.entryTime)
                order by count(r) desc, extract(hour from r.entryTime)
                """, Object[].class)
                .setParameter("branchId", branchId)
                .setParameter("from", from)
                .setParameter("to", to)
                .setMaxResults(1)
                .getResultList();
        Integer peakHour = peak.isEmpty() ? null : ((Number) peak.get(0)[0]).intValue();
        long peakHourEntries = peak.isEmpty() ? 0 : (Long) peak.get(0)[1];

        // [4] 평균 주차 시간: 한쪽이라도 출차가 없으면 비교하지 않음
        Long avgParked = averageParkedMinutes(branchId, from, to);
        Long lastAvgParked = averageParkedMinutes(branchId, lastFrom, lastTo);
        Compare parkedMinutes = (avgParked == null || lastAvgParked == null)
                ? null : Compare.of(avgParked, lastAvgParked);

        // [5] 정산 요금: 출차 차량의 전체 요금에서 아직 안 낸 요금을 뺀 값
        long unpaidFee = unpaidFee(branchId, from, to);
        Compare paidFee = Compare.of(
                totalFee(branchId, from, to) - unpaidFee,
                totalFee(branchId, lastFrom, lastTo) - unpaidFee(branchId, lastFrom, lastTo));

        // 정산 요금이 왜 변했는지: 요금을 낸 차, 무료로 나간 차, 한 대당 평균 요금
        String paidExit = "r.exitTime >= :from and r.exitTime < :to and r.paymentState = PaymentState.PAID";
        String freeExit = "r.exitTime >= :from and r.exitTime < :to and r.paymentState = PaymentState.FREE";
        Compare paidExits = Compare.of(count(paidExit, branchId, from, to), count(paidExit, branchId, lastFrom, lastTo));
        Compare freeExits = Compare.of(count(freeExit, branchId, from, to), count(freeExit, branchId, lastFrom, lastTo));
        Compare avgPaidFee = Compare.of(averagePaidFee(branchId, from, to), averagePaidFee(branchId, lastFrom, lastTo));

        // [6] 미정산 출차, 확인 필요
        long unpaidExits = countUnpaidExits(branchId, from, to);
        long needsCheck = count("r.entryTime >= :from and r.entryTime < :to"
                + " and r.status = RecordStatus.NEEDS_CHECK", branchId, from, to);

        // [7] 밀린 기록: 언제 입차했든 지금까지 처리되지 않은 것
        long totalNeedsCheck = countEnteredBefore("r.status = RecordStatus.NEEDS_CHECK", branchId, to);
        LocalDateTime oldestNeedsCheck = oldestEntryBefore("r.status = RecordStatus.NEEDS_CHECK", branchId, to);
        String stillParked = "r.exitTime is null and r.status in (RecordStatus.ENTERED, RecordStatus.PARKED)";
        long longParked = countEnteredBefore(stillParked, branchId, to.minusHours(24));
        LocalDateTime oldestLongParked = oldestEntryBefore(stillParked, branchId, to.minusHours(24));

        return new WeeklyStatsDto(branch.getName(), from, to, lastFrom, lastTo,
                entries, exits, peakHour, peakHourEntries, busyTimes(branchId, from, to),
                avgParked, parkedMinutes, paidFee, paidExits, freeExits, avgPaidFee, unpaidExits, unpaidFee,
                needsCheck, totalNeedsCheck, oldestNeedsCheck, longParked, oldestLongParked);
    }

    // 정산하지 않고 출차한 차량 수 (보고서의 전주 비교에도 쓴다)
    long countUnpaidExits(Long branchId, LocalDateTime from, LocalDateTime to) {
            return count("r.exitTime >= :from and r.exitTime < :to"
                            + " and r.feeAmount is not null and r.paymentState = PaymentState.UNPAID", branchId, from, to);
    }
    
    // 조건에 맞는 주차 기록 개수
    private long count(String condition, Long branchId, LocalDateTime from, LocalDateTime to) {
        return entityManager.createQuery(
                "select count(r) from ParkingRecordEntity r where r.branch.branchId = :branchId and " + condition,
                Long.class)
                .setParameter("branchId", branchId)
                .setParameter("from", from)
                .setParameter("to", to)
                .getSingleResult();
    }

    // 기준 시각보다 먼저 입차한 기록 중 조건에 맞는 개수
    private long countEnteredBefore(String condition, Long branchId, LocalDateTime before) {
        return entityManager.createQuery(
                "select count(r) from ParkingRecordEntity r where r.branch.branchId = :branchId"
                + " and r.entryTime < :before and " + condition,
                Long.class)
                .setParameter("branchId", branchId)
                .setParameter("before", before)
                .getSingleResult();
    }

    // 기준 시각보다 먼저 입차한 기록 중 조건에 맞는 가장 오래된 입차 시각, 없으면 null
    private LocalDateTime oldestEntryBefore(String condition, Long branchId, LocalDateTime before) {
        return entityManager.createQuery(
                "select min(r.entryTime) from ParkingRecordEntity r where r.branch.branchId = :branchId"
                + " and r.entryTime < :before and " + condition,
                LocalDateTime.class)
                .setParameter("branchId", branchId)
                .setParameter("before", before)
                .getSingleResult();
    }

    // 입차가 많은 요일·시간대 상위 3개 (1대뿐인 시간은 붐빈다고 할 수 없어 뺀다)
    private List<BusyTime> busyTimes(Long branchId, LocalDateTime from, LocalDateTime to) {
        return entityManager.createQuery("""
                select extract(date from r.entryTime), extract(hour from r.entryTime), count(r)
                from ParkingRecordEntity r
                where r.branch.branchId = :branchId
                  and r.entryTime >= :from and r.entryTime < :to
                group by extract(date from r.entryTime), extract(hour from r.entryTime)
                having count(r) >= 2
                order by count(r) desc, extract(date from r.entryTime), extract(hour from r.entryTime)
                """, Object[].class)
                .setParameter("branchId", branchId)
                .setParameter("from", from)
                .setParameter("to", to)
                .setMaxResults(3)
                .getResultList().stream()
                .map(row -> new BusyTime(
                        ((LocalDate) row[0]).getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.KOREAN), // 월요일
                        ((Number) row[1]).intValue(),
                        (Long) row[2]))
                .toList();
    }

    // 요금을 다 내고 나간 차량의 평균 요금 (100원 단위로 반올림), 없으면 0
    private long averagePaidFee(Long branchId, LocalDateTime from, LocalDateTime to) {
        Double average = entityManager.createQuery("""
                select avg(r.feeAmount)
                from ParkingRecordEntity r
                where r.branch.branchId = :branchId
                  and r.exitTime >= :from and r.exitTime < :to
                  and r.paymentState = PaymentState.PAID
                """, Double.class)
                .setParameter("branchId", branchId)
                .setParameter("from", from)
                .setParameter("to", to)
                .getSingleResult();
        return average == null ? 0 : Math.round(average / 100) * 100;
    }

    // 기간 안에 출차한 차량의 전체 요금 (낸 돈 + 안 낸 돈)
    private long totalFee(Long branchId, LocalDateTime from, LocalDateTime to) {
        return sum("""
                select coalesce(sum(r.feeAmount), 0)
                from ParkingRecordEntity r
                where r.branch.branchId = :branchId
                  and r.exitTime >= :from and r.exitTime < :to
                """, branchId, from, to);
    }

    // 기간 안에 정산하지 않고 출차한 차량의 남은 요금 (일부만 결제한 차량은 이미 낸 돈을 뺀다)
    private long unpaidFee(Long branchId, LocalDateTime from, LocalDateTime to) {
        long fee = sum("""
                select coalesce(sum(r.feeAmount), 0)
                from ParkingRecordEntity r
                where r.branch.branchId = :branchId
                  and r.exitTime >= :from and r.exitTime < :to
                  and r.paymentState = PaymentState.UNPAID
                """, branchId, from, to);
        long alreadyPaid = sum("""
                select coalesce(sum(p.amount), 0)
                from PaymentEntity p
                where p.record.branch.branchId = :branchId
                  and p.record.exitTime >= :from and p.record.exitTime < :to
                  and p.record.paymentState = PaymentState.UNPAID
                  and p.status = PaymentStatus.DONE
                """, branchId, from, to);
        return fee - alreadyPaid;
    }

    private long sum(String query, Long branchId, LocalDateTime from, LocalDateTime to) {
        return entityManager.createQuery(query, Long.class)
                .setParameter("branchId", branchId)
                .setParameter("from", from)
                .setParameter("to", to)
                .getSingleResult();
    }

    // 기간 안에 출차한 차량의 평균 주차 시간(분), 출차가 없으면 null
    private Long averageParkedMinutes(Long branchId, LocalDateTime from, LocalDateTime to) {
        List<Object[]> times = entityManager.createQuery("""
                select r.entryTime, r.exitTime
                from ParkingRecordEntity r
                where r.branch.branchId = :branchId
                  and r.exitTime >= :from and r.exitTime < :to
                """, Object[].class)
                .setParameter("branchId", branchId)
                .setParameter("from", from)
                .setParameter("to", to)
                .getResultList();
        if (times.isEmpty()) {
            return null;
        }
        return Math.round(times.stream()
                .mapToLong(t -> Duration.between((LocalDateTime) t[0], (LocalDateTime) t[1]).toMinutes())
                .average()
                .orElse(0));
    }
}