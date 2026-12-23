package com.example.chagok.notification.model.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;

/**
 * local 프로필의 관리자에게만 제공하는 최근 등록 기기 목록입니다.
 * Firebase 인증 키, JWT, 발송용 FID는 응답에 포함하지 않습니다.
 * firebaseEnabled는 서버 SDK 초기화 여부이며 발송 권한이나 실제 기기 도착을 보장하지 않습니다.
 */
public record LocalPushTestTargetsResponse(
        boolean firebaseEnabled, UUID defaultInstallationId, List<Installation> installations) {

    public record Installation(UUID installationId, Long memberId, Platform platform, Instant updatedAt) {
        public static Installation from(PushInstallationEntity entity) {
            return new Installation(entity.getInstallationId(), entity.getMemberId(),
                    entity.getPlatform(), entity.getUpdatedAt());
        }
    }
}
