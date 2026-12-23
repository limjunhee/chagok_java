package com.example.chagok.report.service;

import java.time.LocalDate;
import java.time.LocalDateTime;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.report.model.dto.WeeklyReportDto;
import com.example.chagok.report.model.dto.WeeklyReportDto.AiReport;
import com.example.chagok.report.model.dto.WeeklyStatsDto;

import lombok.extern.slf4j.Slf4j;

// 주간 숫자를 Python에 보내 AI 요약을 받고, 숫자가 맞는지 확인한다
@Slf4j
@Service
public class WeeklyReportService {

    private static final int MAX_TRIES = 2; // 숫자가 틀리면 한 번 더 시도
    private static final Pattern NUMBER = Pattern.compile("\\d+(?:,\\d{3})*(?:\\.\\d+)?"); // 120, 1,200, 1.5

    private final WeeklyStatsService weeklyStatsService;
    private final RestClient pythonApi;

    // 관리자와 주(월요일)마다 하나씩 기억
    private record SavedKey(Long adminId, LocalDateTime from) { }

    private final Map<SavedKey, WeeklyReportDto> savedReports = new ConcurrentHashMap<>(); // 마지막 요약 (서버를 끄면 사라짐)

    // app.plate-api.base-url : 이미 있는 파이썬 주소 설정 그대로 사용
    public WeeklyReportService(WeeklyStatsService weeklyStatsService,
            @Value("${app.plate-api.base-url}") String baseUrl) {
        this.weeklyStatsService = weeklyStatsService;

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(60)); // 첫 요청은 모델을 불러오느라 오래 걸림
        this.pythonApi = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory).build();
    }

    // week: 끝난 주의 날짜 (null이면 이번 주)
    // refresh: true면 기억해 둔 요약을 쓰지 않고 새로 만든다
    public WeeklyReportDto getWeeklyReport(LoginUser loginUser, LocalDate week, boolean refresh) {
        WeeklyStatsDto stats = week == null
                ? weeklyStatsService.getWeeklyStats(loginUser) // 회원이면 여기서 403
                : weeklyStatsService.getWeeklyStats(loginUser, week);

        SavedKey key = new SavedKey(loginUser.id(), stats.from());
        WeeklyReportDto saved = savedReports.get(key);
        boolean reusable = saved != null
                && (week == null ? canReuse(saved.stats(), stats) : saved.stats().equals(stats)); // 끝난 주는 숫자가 그대로일 때만
        if (!refresh && reusable) {
            return saved; // Gemini를 다시 부르지 않음
        }

        try {
            for (int i = 1; i <= MAX_TRIES; i++) {
                AiReport ai = requestReport(stats);
                Set<String> unknown = findUnknownNumbers(ai, stats);
                if (unknown.isEmpty()) {
                    WeeklyReportDto result = new WeeklyReportDto(stats, ai.report(), ai.rules(), null);
                    if (stats.entries().current() + stats.exits().current() > 0) { // "기록이 없습니다"는 기억하지 않음
                        savedReports.put(key, result);
                    }
                    return result;
                }
                log.warn("AI 요약에 집계에 없는 숫자가 있음 ({}번째 시도): {}", i, unknown);
            }
            return withoutReport(stats, "AI 요약의 숫자가 집계와 달라 표시하지 않았습니다. 다시 시도해 주세요.");
        } catch (RestClientException e) { // Python이 꺼져 있거나, 오류를 반환했거나, 시간 초과
            log.warn("AI 요약 요청 실패: {}", e.getMessage());
            return withoutReport(stats, "AI 요약을 만들지 못했습니다. 잠시 후 다시 시도해 주세요.");
        }
    }

    // 같은 지점, 같은 주이고 만든 지 1시간이 안 됐으면 다시 쓴다
    private boolean canReuse(WeeklyStatsDto saved, WeeklyStatsDto now) {
        return saved.branchName().equals(now.branchName())
                && saved.from().equals(now.from())
                && saved.to().isAfter(now.to().minusHours(1));
    }

    // 숫자를 Python에 보내고 요약문 받기
    private AiReport requestReport(WeeklyStatsDto stats) {
        AiReport ai = pythonApi.post()
                .uri("/report/weekly")
                .contentType(MediaType.APPLICATION_JSON)
                .body(stats)
                .retrieve()
                .body(AiReport.class); // retrieve().body(AiReport.class) -> 응답 JSON을 record로 변환(503이 오면 예외 발생)
        if (ai == null || ai.report() == null || ai.rules() == null) {
            throw new RestClientException("AI 요약 응답 형식이 올바르지 않습니다.");
        }
        return ai;
    }

    // AI가 실패해도 숫자는 그대로 보여준다
    private WeeklyReportDto withoutReport(WeeklyStatsDto stats, String notice) {
        return new WeeklyReportDto(stats, null, List.of(), notice);
    }

    // 요약문의 숫자 중, 우리가 보낸 숫자와 규정 어디에도 없는 것 찾기
    private Set<String> findUnknownNumbers(AiReport ai, WeeklyStatsDto stats) {
        Set<String> allowed = numbersIn(stats.toString()); // record의 toString()에는 모든 값이 들어 있음
        allowed.addAll(numbersIn(ai.rules().toString())); // "제42조", "3회 이상" 같은 규정 속 숫자

        Set<String> unknown = numbersIn(ai.report());
        unknown.removeAll(allowed); // 요약문의 숫자에서 허용된 숫자를 뺀다 -> 남은게 있으면? -> AI가 지어낸 숫자
        return unknown;
    }

    // 글에서 숫자만 모으기 ("1,200" → "1200", "05" → "5")
    private Set<String> numbersIn(String text) {
        Set<String> numbers = new HashSet<>();
        Matcher matcher = NUMBER.matcher(text);
        while (matcher.find()) {
            numbers.add(matcher.group().replace(",", "").replaceFirst("^0+(?=\\d)", ""));
        }
        return numbers;
    }
}