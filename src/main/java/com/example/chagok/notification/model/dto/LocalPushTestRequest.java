package com.example.chagok.notification.model.dto;

import java.util.UUID;

/**
 * 관리자 로컬 테스트에서 선택한 설치 UUID입니다.
 * Firebase가 발급한 FID가 아니라 앱이 생성해 DB의 installation_id에 저장한 UUID를 받습니다.
 * 메시지 내용은 서버의 고정 테스트 문구를 사용하며 한 번에 기기 한 대에만 발송합니다.
 */
public record LocalPushTestRequest(UUID installationId) {
}
