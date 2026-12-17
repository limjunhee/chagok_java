package com.example.chagok.report.service;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.report.model.dto.WeeklyStatsDto;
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

    public WeeklyStatsDto getWeeklyStats(LoginUser loginUser) {
        BranchEntity branch = accessChecker.findAdmin(loginUser).getBranch(); // 회원이면 403
        Long branchId = branch.getBranchId();

        // [1] 기간: 이번 주 월요일 00:00 ~ 지금, 지난주도 같은 길이만큼
        LocalDateTime to = LocalDateTime.now(ZoneId.of("Asia/Seoul")).truncatedTo(ChronoUnit.SECONDS);
        LocalDateTime from = to.toLocalDate().with(DayOfWeek.MONDAY).atStartOfDay(); // .with(DayOfWeek.MONDAY) -> 그 주의 월요일로 이동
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

        // [4] 미정산 출차, 확인 필요
        long unpaidExits = count("r.exitTime >= :from and r.exitTime < :to"
                + " and r.feeAmount is not null and r.paymentState = PaymentState.UNPAID", branchId, from, to);
        long needsCheck = count("r.entryTime >= :from and r.entryTime < :to"
                + " and r.status = RecordStatus.NEEDS_CHECK", branchId, from, to);

        return new WeeklyStatsDto(branch.getName(), from, to, lastFrom, lastTo,
                entries, exits, peakHour, peakHourEntries,
                averageParkedMinutes(branchId, from, to), unpaidExits, needsCheck);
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