package com.example.chagok.report.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.report.model.dto.WeeklyChartDto;
import com.example.chagok.report.model.dto.WeeklyStatsDto;
import com.example.chagok.report.model.dto.WeeklyChartDto.BusyHour;
import com.example.chagok.report.model.dto.WeeklyChartDto.Day;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class WeeklyChartService {
    private final AccessChecker accessChecker;
    private final EntityManager entityManager;
    private final WeeklyStatsService weeklyStatsService;

    // week : 보고할 주에 속한 아무 날짜 (단, 끝나지 않은 주면 400)
    public WeeklyChartDto getWeeklyCharts(LoginUser loginUser, LocalDate week) {
        Long branchId = accessChecker.findAdmin(loginUser).getBranch().getBranchId(); // 회원이면 403
        WeeklyStatsDto stats = weeklyStatsService.getWeeklyStats(loginUser, week);
        LocalDate monday = stats.from().toLocalDate();

        // [1] 입차: 두 주를 날짜·시간별로 한 번에 세서, 요일별 합계와 혼잡표에 같이 사용
        Map<LocalDate, Long> entries = new HashMap<>();
        List<BusyHour> busyHours = new ArrayList<>();
        for (Object[] row : entriesByHour(branchId, stats.lastFrom(), stats.to())){
            LocalDate date = (LocalDate) row[0];
            int hour = ((Number) row[1]).intValue();
            long count = (Long) row[2];

            entries.merge(date, count, Long::sum); // 그 날짜가 처음이면 넣고, 있으면 더하기
            if (!date.isBefore(monday)) { // 혼잡표에는 보고하는 주만
                busyHours.add(new BusyHour(date.getDayOfWeek().getValue() - 1, hour, count));
            }
        }

        // [2] 정산 요금: 출차한 날짜별로 낸 돈
        Map<LocalDate, Long> fees = paidFeeByDate(branchId, stats.lastFrom(), stats.to());

        // [3] 월요일부터 7칸 (기록이 없는 날은 0)
        List<Day> days = new ArrayList<>(); // 각 요일마다 정상된 돈을 담은 리스트
        for(int i = 0; i <= 6; i++){
            LocalDate date = monday.plusDays(i);
            LocalDate lastDate = date.minusWeeks(1); // 
            days.add(new Day(
                    date.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.KOREAN), // 월
                    entries.getOrDefault(date, 0L), entries.getOrDefault(lastDate, 0L),
                    fees.getOrDefault(date, 0L), fees.getOrDefault(lastDate, 0L)));
        }

        long lastUnpaidExits = weeklyStatsService.countUnpaidExits(branchId, stats.lastFrom(), stats.lastTo());
        return new WeeklyChartDto(stats, lastUnpaidExits, days, busyHours);
    }

    // 날짜·시간별 입차 수: [날짜, 시, 개수]
    private List<Object[]> entriesByHour(Long branchId, LocalDateTime from, LocalDateTime to) {
        return entityManager.createQuery("""
            select extract(date from r.entryTime), extract(hour from r.entryTime), count(r)
            from ParkingRecordEntity r
            where r.branch.branchId = :branchId
                and r.entryTime >= :from and r.entryTime < :to
            group by extract(date from r.entryTime), extract(hour from r.entryTime)
            """, Object[].class)
            .setParameter("branchId", branchId)
            .setParameter("from", from)
            .setParameter("to", to)
            .getResultList();
    }

    // 출차한 날짜별 정산 요금 (7일짜리 모두 더하면 WeeklyStatsDto의 paidFee와 같음)
    // paidFee = 일주일 정산 요금의 합계, 이 메서드는 이걸 날짜별로 쪼갠 것이다.
    private Map<LocalDate, Long> paidFeeByDate(Long branchId, LocalDateTime from, LocalDateTime to) {
        Map<LocalDate, Long> fees = new HashMap<>();

        // 미정산을 제외한 출차 요금
        addFees(fees, """
                select extract(date from r.exitTime), sum(r.feeAmount)
                from ParkingRecordEntity r
                where r.branch.branchId = :branchId
                  and r.exitTime >= :from and r.exitTime < :to
                  and r.feeAmount is not null
                  and (r.paymentState is null or r.paymentState <> PaymentState.UNPAID)
                group by extract(date from r.exitTime)
                """, branchId, from, to);
        
        // 일부만 내고 나간 미정산 차량이 이미 낸 돈
        addFees(fees, """
                select extract(date from p.record.exitTime), sum(p.amount)
                from PaymentEntity p
                where p.record.branch.branchId = :branchId
                  and p.record.exitTime >= :from and p.record.exitTime < :to
                  and p.record.paymentState = PaymentState.UNPAID
                  and p.status = PaymentStatus.DONE
                group by extract(date from p.record.exitTime)
                """, branchId, from, to);
        return fees;
    }

    // [날짜, 금액] 결과를 날짜별로 더하기
    private void addFees(Map<LocalDate, Long> fees, String query, Long branchId, LocalDateTime from, LocalDateTime to) {
        entityManager.createQuery(query, Object[].class)
                .setParameter("branchId", branchId)
                .setParameter("from", from)
                .setParameter("to", to)
                .getResultList()
                .forEach(row -> fees.merge((LocalDate) row[0], (Long) row[1], Long::sum));
    }
}
