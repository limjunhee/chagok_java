package com.example.chagok.notification.sse;

import java.io.IOException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import lombok.RequiredArgsConstructor;

// SSE 연결 만들기·이벤트 보내기·하트비트
@Service
@RequiredArgsConstructor
public class SseService {

    private final SseEmitterRepository sseEmitterRepository;

    // 연결 유지 시간 (기본 30분). 끊기면 브라우저가 다시 연결함
    @Value("${app.sse.timeout-ms:1800000}")
    private long timeoutMs;

    // 새 연결 만들기
    public SseEmitter subscribe(Long adminId) {
        SseEmitter emitter = new SseEmitter(timeoutMs);
        sseEmitterRepository.add(adminId, emitter);

        // 연결이 끝나면(정상 종료·시간 초과·오류) 보관소에서 빼기
        emitter.onCompletion(() -> sseEmitterRepository.remove(adminId, emitter));
        emitter.onTimeout(emitter::complete); // 시간 초과 → 정상 종료 처리 (안 하면 시간 초과 경고 로그가 남음) → onCompletion 실행
        emitter.onError(e -> sseEmitterRepository.remove(adminId, emitter));

        // 연결하자마자 한 번 보내기: 보내지 않으면 첫 알림 전까지 응답이 시작되지 않아 연결이 안 열린 것처럼 보임
        send(adminId, emitter, "connect", "connected");
        return emitter;
    }

    // 한 관리자의 모든 연결(탭)에 이벤트 보내기
    public void send(Long adminId, String eventName, Object data) {
        for (SseEmitter emitter : sseEmitterRepository.get(adminId)) {
            send(adminId, emitter, eventName, data);
        }
    }

    // 관리자 인증을 거쳐 연결된 모든 탭에 목록 갱신 신호 보내기
    public void broadcast(String eventName, Object data) {
        sseEmitterRepository.getAll().keySet().forEach(adminId -> send(adminId, eventName, data));
    }

    private void send(Long adminId, SseEmitter emitter, String eventName, Object data) {
        try {
            // data가 객체면 JSON으로 바뀌어 전송됨
            emitter.send(SseEmitter.event().name(eventName).data(data));
        } catch (IOException | IllegalStateException e) {
            // 브라우저가 이미 닫혔거나 끝난 연결 → 보관소에서 빼기
            sseEmitterRepository.remove(adminId, emitter);
        }
    }

    // 30초마다 하트비트 (주석 한 줄 ": ping")
    // 끊긴 연결을 찾아서 정리하고, 중간 장비가 조용한 연결을 끊지 않게 함
    @Scheduled(fixedRate = 30_000)
    public void heartbeat() {
        sseEmitterRepository.getAll().forEach((adminId, list) -> {
            for (SseEmitter emitter : list) {
                try {
                    emitter.send(SseEmitter.event().comment("ping"));
                } catch (IOException | IllegalStateException e) {
                    sseEmitterRepository.remove(adminId, emitter);
                }
            }
        });
    }
}
