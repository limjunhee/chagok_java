package com.example.chagok.notification.service;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.notification.model.dto.PushInstallationRequest;
import com.example.chagok.notification.model.dto.LocalPushTestTargetsResponse.Installation;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;
import com.example.chagok.notification.repository.PushInstallationRepository;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.Notification;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@RequiredArgsConstructor
public class MemberPushInstallationService {

    private final PushInstallationRepository pushInstallationRepository;
    private final MemberRepository memberRepository;
    private final FirebasePushSender firebasePushSender;
    private final PushInstallationChangeNotifier pushInstallationChangeNotifier;

    @Transactional(readOnly = true)
    public List<Installation> listRecentTestInstallations() {
        return pushInstallationRepository.findTop100ByOrderByUpdatedAtDescInstallationIdAsc()
                .stream().map(Installation::from).toList();
    }

    public boolean isPushEnabled() {
        return firebasePushSender.isEnabled();
    }

    @Transactional
    public void register(Long memberId, UUID installationId, PushInstallationRequest request) {
        if (request.fid() == null || request.fid().isBlank() || request.fid().length() > 255) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "fid는 1~255자의 값이어야 합니다.");
        }
        if (request.platform() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "platform은 ANDROID 또는 WEB이어야 합니다.");
        }

        // 탈퇴 처리와 같은 회원 행을 잠가 기존 JWT로 탈퇴 후 기기가 다시 등록되는 것을 막습니다.
        memberRepository.findByMemberIdForUpdate(memberId)
                .filter(member -> member.getStatus() != MemberStatus.WITHDRAWN)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "등록할 수 없는 회원입니다."));
        pushInstallationRepository.upsert(installationId, request.fid(), memberId, request.platform().name());
        pushInstallationChangeNotifier.changed();
        // FID/JWT/인증 키는 기록하지 않습니다. 이 설치의 등록/삭제 경로를 추적하기 위한 최소 정보입니다.
        log.info("Push installation registration requested installationId={} memberId={} platform={}",
                installationId, memberId, request.platform());
    }

    @Transactional
    public void unregister(Long memberId, UUID installationId, boolean confirmed) {
        if (!confirmed) {
            // 프런트 수정 전부터 실행 중인 앱이 로그아웃 DELETE를 보내도 서버에서 보존합니다.
            // 이 표시는 삭제 인증 수단이 아닙니다. 위 컨트롤러의 회원 인증/본인 소유권 조건은 그대로 적용됩니다.
            log.info("Push installation retained reason=UNCONFIRMED_DELETE installationId={} memberId={}",
                    installationId, memberId);
            return;
        }
        log.info("Push installation removal requested reason=EXPLICIT_USER_ACTION installationId={} memberId={}",
                installationId, memberId);
        pushInstallationRepository.deleteOwned(installationId, memberId);
        pushInstallationChangeNotifier.changed();
    }

    @Transactional
    public void removeMemberInstallations(Long memberId) {
        log.info("Push installation cleanup requested reason=MEMBER_REMOVAL memberId={}", memberId);
        pushInstallationRepository.deleteByMemberId(memberId);
        pushInstallationChangeNotifier.changed();
    }

    public void sendTest(Long memberId, UUID installationId) {
        PushInstallationEntity installation = pushInstallationRepository
                .findByInstallationIdAndMemberId(installationId, memberId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "등록된 기기를 찾을 수 없습니다."));
        sendTest(installation, "차곡 테스트 알림", "차곡 푸시 알림 연결을 확인했습니다.");
    }

    public void sendAdminTest(UUID installationId) {
        PushInstallationEntity installation = pushInstallationRepository.findById(installationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "등록된 기기를 찾을 수 없습니다."));
        sendTest(installation, "차곡 테스트", "버튼 연결 성공");
    }

    public void sendAdminTest(Long memberId, UUID installationId, String title, String body) {
        PushInstallationEntity installation = pushInstallationRepository
                .findByInstallationIdAndMemberId(installationId, memberId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "선택한 회원에게 등록된 기기를 찾을 수 없습니다."));
        sendTest(installation, title, body);
    }

    public FirebasePushSender.SendResult dispatchRawMessage(
            PushInstallationEntity installation, String title, String body) {
        Message.Builder builder = Message.builder()
                .setFid(installation.getFid())
                .putData("type", "TEST");
        if (installation.getPlatform() == Platform.WEB) {
            // 웹은 Worker가 직접 한 번 표시하는 data-only 메시지를 사용합니다.
            // notification과 showNotification을 함께 사용하면 같은 알림이 두 번 뜰 수 있습니다.
            // 클릭 이동은 Worker가 같은 origin의 앱으로 처리하므로 HTTP localhost에서도
            // HTTPS 전용 fcm_options.link나 클라이언트가 보낸 임의 URL에 의존하지 않습니다.
            builder.putData("title", title).putData("body", body);
        } else {
            // Android는 기존처럼 시스템이 백그라운드 알림을 표시하는 notification을 유지합니다.
            builder.setNotification(Notification.builder().setTitle(title).setBody(body).build());
        }
        FirebasePushSender.SendResult result = firebasePushSender.send(builder.build());
        if (result == FirebasePushSender.SendResult.UNREGISTERED) {
            // 발송 중 소유자나 FID가 바뀐 경우 새 등록을 보존합니다.
            log.warn("Push installation cleanup requested reason=FCM_UNREGISTERED installationId={} memberId={}",
                    installation.getInstallationId(), installation.getMemberId());
            pushInstallationRepository.deleteOwnedWithFid(
                    installation.getInstallationId(), installation.getMemberId(), installation.getFid());
            pushInstallationChangeNotifier.changed();
        }
        return result;
    }

    private void sendTest(PushInstallationEntity installation, String title, String body) {
        switch (dispatchRawMessage(installation, title, body)) {
            case ACCEPTED -> { }
            case UNREGISTERED -> throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Firebase에 등록된 기기를 찾을 수 없습니다.");
            case TEMPORARY_FAILURE -> throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "푸시 발송이 일시적으로 실패했습니다.");
            case DISABLED -> throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Firebase 발송이 비활성화되어 있습니다. 서버의 FCM_PROJECT_ID와 ADC 인증 설정을 확인한 뒤 재시작하세요.");
            case FAILED -> throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Firebase가 푸시 발송을 거부했습니다.");
        }
    }
}
