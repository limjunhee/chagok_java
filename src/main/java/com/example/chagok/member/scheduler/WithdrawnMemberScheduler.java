package com.example.chagok.member.scheduler;

import java.time.LocalDateTime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.example.chagok.member.service.MemberService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

// 탈퇴 회원 자동 삭제: 하루 1번, 탈퇴 상태로 일정 기간이 지난 회원을 실제로 삭제
@Slf4j
@Component
@RequiredArgsConstructor
public class WithdrawnMemberScheduler {

    private final MemberService memberService;

    // 탈퇴 후 보관 기간(일). 기본 30일
    @Value("${app.member.withdrawn-retention-days:30}")
    private long retentionDays;

    // 매일 새벽 4시(한국 시간)에 실행 (초 분 시 일 월 요일)
    @Scheduled(cron = "${app.member.cleanup-cron:0 0 4 * * *}", zone = "Asia/Seoul")
    public void deleteWithdrawnMembers() {
        // 이 시각보다 updated_at이 이전인 탈퇴 회원이 삭제 대상
        LocalDateTime cutoff = LocalDateTime.now().minusDays(retentionDays);
        int count = memberService.deleteWithdrawnMembers(cutoff);
        log.info("탈퇴 회원 정리 완료: {}명 삭제 (기준 시각 {})", count, cutoff);
    }
}