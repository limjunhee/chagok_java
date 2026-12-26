package com.example.chagok.report.service;

import java.time.LocalDate;
import java.time.ZoneId;

import java.io.UnsupportedEncodingException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.report.model.dto.WeeklyReportDto;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

// 지난주 주간 보고서 PDF를 관리자가 저장해 둔 이메일로 보낸다
@Slf4j
@Service
@RequiredArgsConstructor
public class ReportMailService {

    private final AccessChecker accessChecker;
    private final WeeklyReportService weeklyReportService;
    private final ReportPdfService reportPdfService;
    private final JavaMailSender mailSender; // application.properties의 spring.mail 설정으로 자동 생성

    @Value("${spring.mail.username}")
    private String from; // 보내는 Gmail 주소

    public void sendLastWeek(LoginUser loginUser) {
        AdminEntity admin = accessChecker.findAdmin(loginUser); // 회원이면 403
        String to = admin.getReportEmail();
        if (to == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "보고서를 받을 이메일을 먼저 저장해 주세요.");
        }
        if (from.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "보내는 메일 계정이 설정되지 않았습니다.");
        }

        // AI가 할 일을 못 썼으면 빈 보고서를 보내지 않는다 (잘 썼으면 기억해 둔 글이 PDF에도 그대로 쓰인다)
        LocalDate lastWeek = LocalDate.now(ZoneId.of("Asia/Seoul")).minusWeeks(1);
        WeeklyReportDto report = weeklyReportService.getWeeklyReport(loginUser, lastWeek, false);
        if (report.report() == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "AI가 할 일을 쓰지 못해 메일을 보내지 않았습니다. 잠시 후 다시 시도해 주세요.");
        }

        byte[] pdf = reportPdfService.createLastWeekPdf(loginUser.id());
        LocalDate monday = report.stats().from().toLocalDate();
        String title = "%s 주간 운영 보고서 (%s ~ %s)"
                .formatted(report.stats().branchName(), monday, monday.plusDays(6));
        sendMail(to, title, pdf);
    }

    private void sendMail(String to, String title, byte[] pdf) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8"); // true: 파일 첨부 가능
            helper.setFrom(from, "차곡 주차 관리");
            helper.setTo(to);
            helper.setSubject("[차곡] " + title);
            helper.setText("안녕하세요. 차곡 주차 관리 플랫폼입니다.\n\n"
                    + title + "를 첨부합니다.\n\n"
                    + "메일 설정은 관리자 웹 대시보드의 'AI 주간 요약'에서 바꿀 수 있습니다.");
            helper.addAttachment(title + ".pdf", new ByteArrayResource(pdf), "application/pdf");
            mailSender.send(message);
        } catch (MessagingException | MailException | UnsupportedEncodingException e) {
            log.warn("주간 보고서 메일 전송 실패", e);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "메일을 보내지 못했습니다. 메일 계정 설정을 확인해 주세요.", e);
        }
    }
}