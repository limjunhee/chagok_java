package com.example.chagok.report.service;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.config.jwt.AuthCookie;
import com.example.chagok.config.jwt.JwtProvider;
import com.example.chagok.config.jwt.LoginUser;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.options.Cookie;

// 지난 주 주간 보고서 화면을 화면 없는 크롬으로 열어 PDF로 만든다.
@Service
public class ReportPdfService {

    private static final double WAIT_MS = 60_000; // AI가 할 일을 다 쓸 때까지 기다리는 최대 시간

    private final JwtProvider jwtProvider;
    private final String webUrl;

    public ReportPdfService(JwtProvider jwtProvider, @Value("${app.web.base-url}") String webUrl) {
        this.jwtProvider = jwtProvider;
        this.webUrl = webUrl;
    }

    public byte[] createLastWeekPdf(Long adminId) {
        // 깔려 있는 크롬을 쓰므로 Playwright 전용 브라우저는 내려받지 않는다
        Playwright.CreateOptions options = new Playwright.CreateOptions()
                .setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1"));

        // try 괄호에 넣으면 끝난 뒤 크롬이 자동으로 닫힌다
        try (Playwright playwright = Playwright.create(options);
                Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setChannel("chrome"));
                BrowserContext context = browser.newContext()) {

            // 이 관리자로 로그인한 것처럼 쿠키를 넣는다
            String token = jwtProvider.createToken(adminId, LoginUser.ROLE_ADMIN);
            context.addCookies(List.of(new Cookie(AuthCookie.NAME, token).setUrl(webUrl).setHttpOnly(true)));

            Page page = context.newPage();
            page.navigate(webUrl + "/reports/weekly"); // week를 안 보내면 지난주

            // 'PDF로 저장' 버튼은 숫자와 할 일이 다 나와야 눌러진다 → 그때까지 기다린다
            page.waitForSelector(".wp-bar .btn--dark:enabled",
                    new Page.WaitForSelectorOptions().setTimeout(WAIT_MS));
            page.evaluate("document.fonts.ready.then(() => true)"); // 글꼴까지 다 불러온 뒤

            return page.pdf(new Page.PdfOptions().setPreferCSSPageSize(true)); // A4 크기는 화면의 @page를 따름
        } catch (PlaywrightException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "보고서 PDF를 만들지 못했습니다. 관리자 웹이 켜져 있는지 확인해 주세요.", e);
        }
    }
}