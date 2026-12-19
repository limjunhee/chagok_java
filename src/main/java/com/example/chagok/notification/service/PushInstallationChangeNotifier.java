package com.example.chagok.notification.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.example.chagok.notification.sse.SseService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PushInstallationChangeNotifier {

    public static final String PUSH_INSTALLATIONS_CHANGED = "push-installations-changed";

    private final SseService sseService;

    public void changed() {
        // 대상 목록은 모든 관리자에게 동일합니다. 회원/기기 정보 없이 재조회 신호만 보냅니다.
        // 등록/해제/탈퇴 트랜잭션이 확정된 뒤 조회해야 삭제 전 목록이 다시 표시되지 않습니다.
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    broadcast();
                }
            });
        } else {
            // FCM 무효 기기 정리는 저장소의 삭제 트랜잭션이 끝난 뒤 이 경로로 들어옵니다.
            broadcast();
        }
    }

    private void broadcast() {
        sseService.broadcast(PUSH_INSTALLATIONS_CHANGED, "changed");
    }
}
