package com.example.chagok.notification.sse;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

// 지금 열려 있는 SSE 연결 보관소 (DB가 아니라 서버 메모리에 저장)
// 관리자 id → 연결 목록 (같은 관리자가 탭을 여러 개 열면 연결도 여러 개)
// 여러 요청이 동시에 넣고 빼므로 동시성에 안전한 Map·List 사용
@Component
public class SseEmitterRepository {

    private final Map<Long, List<SseEmitter>> emitters = new ConcurrentHashMap<>();

    public void add(Long adminId, SseEmitter emitter) {
        // compute: 이 관리자 칸을 잠근 상태에서 "없으면 만들고 추가"를 한 번에 처리
        emitters.compute(adminId, (id, list) -> {
            if (list == null) {
                list = new CopyOnWriteArrayList<>();
            }
            list.add(emitter);
            return list;
        });
    }

    public void remove(Long adminId, SseEmitter emitter) {
        // 연결을 빼고, 남은 연결이 없으면 관리자 칸도 지움 (null 반환 = 칸 삭제)
        emitters.computeIfPresent(adminId, (id, list) -> {
            list.remove(emitter);
            return list.isEmpty() ? null : list;
        });
    }

    // 한 관리자의 연결 목록 (없으면 빈 목록)
    public List<SseEmitter> get(Long adminId) {
        return emitters.getOrDefault(adminId, List.of());
    }

    // 전체 연결 (하트비트용)
    public Map<Long, List<SseEmitter>> getAll() {
        return emitters;
    }
}