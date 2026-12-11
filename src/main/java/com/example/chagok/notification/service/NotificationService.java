package com.example.chagok.notification.service;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.repository.AdminRepository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.notification.model.dto.NotificationDto;
import com.example.chagok.notification.model.dto.NotificationListDto;
import com.example.chagok.notification.model.entity.NotificationEntity;
import com.example.chagok.notification.model.entity.NotificationType;
import com.example.chagok.notification.repository.NotificationRepository;
import com.example.chagok.notification.sse.SseService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class NotificationService {

    // 주차 기록이 바뀌었다는 화면 갱신 신호 이름
    // React가 이 이름으로 받는다.
    public static final String PARKING_CHANGED = "parking";

    private final NotificationRepository notificationRepository;
    private final AdminRepository adminRepository;
    private final AccessChecker accessChecker;
    private final SseService sseService;

    // 실시간 알림 연결 (관리자만)
    // DB를 조회하지 않고 토큰 정보만 확인: 연결이 열려 있는 동안 DB 연결을 붙잡지 않도록
    // accessChecker는 @Transactional이라 호출만 해도 DB 연결을 가져오므로, 로그인 확인을 여기서 직접 함
    public SseEmitter subscribe(LoginUser loginUser) {
        if (loginUser == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
        }
        if (!loginUser.isAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "관리자만 알림을 받을 수 있습니다.");
        }
        return sseService.subscribe(loginUser.id());
    }

    // 한 지점의 관리자 모두에게 알림 저장 + 실시간 전송 (다른 기능에서 호출하는 공용 메서드)
    @Transactional
    public void notifyBranchAdmins(Long branchId, NotificationType type, String message, Long relatedId) {
        List<NotificationEntity> notifications = adminRepository.findAllByBranch_BranchId(branchId).stream()
                .map(admin -> NotificationEntity.builder()
                        .adminId(admin.getAdminId())
                        .branchId(branchId)
                        .type(type)
                        .message(message)
                        .relatedId(relatedId)
                        .build())
                .toList();

        notificationRepository.saveAll(notifications);

        // DB 저장이 확정(커밋)된 뒤에 전송
        // → 화면이 알림을 받고 목록을 다시 불러왔는데 아직 저장 전인 상황, 저장이 실패했는데 알림만 간 상황 방지
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (NotificationEntity notification : notifications) {
                    sseService.send(notification.getAdminId(), "notification", NotificationDto.from(notification));
                }
            }
        });
    }

    // 한 지점의 관리자 모두에게 화면 갱신 신호만 보내기 (DB에 알림 저장 X)
    // 저장이 확정(커밋)된 뒤에 보낸다 -> 화면을 다시 불러왔을 때, 바뀐 값이 보이도록
    @Transactional // 트랜잭션 밖에서 불려도 동작하게 하기 위한 안전장치
                   // saveRecognition 안에서 부르면 그 트랜잭션에 합류한다.
    public void signalBranchAdmins(Long branchId, String eventName){
        List<Long> adminIds = adminRepository.findAllByBranch_BranchId(branchId).stream()
                                .map(AdminEntity::getAdminId)
                                .toList();
        
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override 
            public void afterCommit() {
                for (Long adminId : adminIds) {
                    sseService.send(adminId, eventName, "changed");
                }
            }
        });
    }

    // 내 알림 목록 (최근 50개, 최신순) + 안 읽은 개수
    @Transactional(readOnly = true)
    public NotificationListDto getNotificationAll(LoginUser loginUser) {
        Long adminId = accessChecker.findAdmin(loginUser).getAdminId();
        List<NotificationDto> notifications = notificationRepository
                .findTop50ByAdminIdOrderByNotificationIdDesc(adminId)
                .stream()
                .map(NotificationDto::from)
                .toList();
        return new NotificationListDto(notificationRepository.countByAdminIdAndReadFalse(adminId), notifications);
    }

    // 알림 하나 읽음 처리 (내 알림만)
    @Transactional
    public NotificationDto readNotification(LoginUser loginUser, Long notificationId) {
        Long adminId = accessChecker.findAdmin(loginUser).getAdminId();
        NotificationEntity notification = notificationRepository.findById(notificationId)
                .filter(n -> n.getAdminId().equals(adminId)) // 남의 알림은 없는 것처럼 404
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "알림을 찾을 수 없습니다."));
        notification.markRead(); // 트랜잭션이 끝날 때 자동 저장
        return NotificationDto.from(notification);
    }

    // 내 알림 모두 읽음 처리
    @Transactional
    public void readNotificationAll(LoginUser loginUser) {
        Long adminId = accessChecker.findAdmin(loginUser).getAdminId();
        notificationRepository.markAllRead(adminId);
    }

    // 테스트 알림: 내 지점 관리자 모두에게 보내기 (SSE 동작 확인용)
    @Transactional
    public void sendTestNotification(LoginUser loginUser) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        notifyBranchAdmins(admin.getBranch().getBranchId(), NotificationType.TEST,
                admin.getName() + " 관리자가 보낸 테스트 알림입니다.", null);
    }
}