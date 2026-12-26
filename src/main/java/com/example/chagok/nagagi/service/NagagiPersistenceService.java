package com.example.chagok.nagagi.service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.PaymentState;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.nagagi.NagagiException;
import com.example.chagok.nagagi.dto.NagagiDtos.DetectionItem;
import com.example.chagok.nagagi.entity.NagagiDetectionEntity;
import com.example.chagok.nagagi.entity.NagagiExitIdempotencyEntity;
import com.example.chagok.nagagi.entity.NagagiFeeSnapshotEntity;
import com.example.chagok.nagagi.entity.NagagiPushDeliveryEntity;
import com.example.chagok.nagagi.entity.NagagiPushRequestEntity;
import com.example.chagok.nagagi.entity.NagagiSessionEntity;
import com.example.chagok.nagagi.repository.NagagiDetectionRepository;
import com.example.chagok.nagagi.repository.NagagiDomainQueryRepository;
import com.example.chagok.nagagi.repository.NagagiExitIdempotencyRepository;
import com.example.chagok.nagagi.repository.NagagiFeeSnapshotRepository;
import com.example.chagok.nagagi.repository.NagagiPushDeliveryRepository;
import com.example.chagok.nagagi.repository.NagagiPushRequestRepository;
import com.example.chagok.nagagi.repository.NagagiSessionRepository;
import com.example.chagok.nagagi.service.NagagiFeeCalculatorAdapter.FeeCalculationResult;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.payment.repository.PaymentRepository;
import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.repository.VehicleRepository;
import com.example.chagok.Parking_record.service.ParkingStateTransitions;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class NagagiPersistenceService {

    public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final AccessChecker accessChecker;
    private final NagagiSessionRepository sessionRepository;
    private final NagagiDetectionRepository detectionRepository;
    private final NagagiFeeSnapshotRepository snapshotRepository;
    private final NagagiPushRequestRepository pushRequestRepository;
    private final NagagiPushDeliveryRepository pushDeliveryRepository;
    private final NagagiExitIdempotencyRepository exitIdempotencyRepository;
    private final NagagiDomainQueryRepository domainQueryRepository;
    private final NagagiFeeCalculatorAdapter feeAdapter;
    private final VehicleRepository vehicleRepository;
    private final ParkingRecordRepository parkingRecordRepository;
    private final SeatRepository seatRepository;
    private final PaymentRepository paymentRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectProvider<NotificationService> notificationServiceProvider;
    private final Clock clock;

    public LocalDateTime nowSeoul() {
        return ZonedDateTime.now(clock).withZoneSameInstant(SEOUL).toLocalDateTime();
    }

    @Transactional(readOnly = true)
    public AuthorizedAdminBranch resolveAuthorizedAdmin(LoginUser loginUser) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        Long branchId = admin.getBranch().getBranchId();
        accessChecker.checkAdminBranch(loginUser, branchId);
        return new AuthorizedAdminBranch(admin.getAdminId(), branchId);
    }

    @Transactional(readOnly = true)
    public NagagiSessionEntity requireOwnedSession(LoginUser loginUser, String sessionId) {
        AuthorizedAdminBranch admin = resolveAuthorizedAdmin(loginUser);
        if (sessionId == null || sessionId.isBlank()) {
            throw NagagiException.notFound("SESSION_NOT_FOUND", "나가기 분석 세션을 찾을 수 없습니다.");
        }
        NagagiSessionEntity session = sessionRepository.findById(sessionId)
                .orElseThrow(() -> NagagiException.notFound("SESSION_NOT_FOUND", "나가기 분석 세션을 찾을 수 없습니다."));
        // 타 지점 접근 차단 (AccessChecker로 담당 지점 재검증)
        accessChecker.checkAdminBranch(loginUser, session.getBranchId());
        if (!session.getAdminId().equals(admin.adminId())) {
            throw NagagiException.forbidden("SESSION_FORBIDDEN", "본인이 시작한 나가기 분석 세션만 접근할 수 있습니다.");
        }
        return session;
    }

    @Transactional(readOnly = true)
    public Optional<NagagiSessionEntity> findSessionByOwnerAndRequestId(
            Long adminId, Long branchId, String requestId) {
        return sessionRepository.findByAdminIdAndBranchIdAndRequestId(adminId, branchId, requestId);
    }

    @Transactional(readOnly = true)
    public Optional<NagagiSessionEntity> findLatestSession(Long adminId, Long branchId) {
        return sessionRepository.findFirstByAdminIdAndBranchIdOrderByCreatedAtDesc(adminId, branchId);
    }

    @Transactional(readOnly = true)
    public Optional<NagagiSessionEntity> findSessionById(String sessionId) {
        return sessionRepository.findById(sessionId);
    }

    @Transactional
    public NagagiSessionEntity createSessionRecord(
            String sessionId,
            Long adminId,
            Long branchId,
            String requestId,
            String mediaPath,
            String mediaContentType,
            long mediaSizeBytes,
            LocalDateTime mediaExpiresAt) {
        LocalDateTime now = nowSeoul();
        NagagiSessionEntity entity = NagagiSessionEntity.builder()
                .sessionId(sessionId)
                .adminId(adminId)
                .branchId(branchId)
                .requestId(requestId)
                .analysisStatus(NagagiSessionEntity.STATUS_ACCEPTED)
                .progress(0)
                .lastSeq(0L)
                .mediaPath(mediaPath)
                .mediaContentType(mediaContentType)
                .mediaSizeBytes(mediaSizeBytes)
                .mediaExpiresAt(mediaExpiresAt)
                .createdAt(now)
                .updatedAt(now)
                .build();
        return sessionRepository.saveAndFlush(entity);
    }

    @Transactional
    public void updateSessionState(
            String sessionId,
            String analysisStatus,
            Integer progress,
            Long lastSeq,
            String errorCode,
            String errorMessage,
            boolean updateError,
            boolean markFinished,
            LocalDateTime mediaExpiresAt) {
        sessionRepository.findById(sessionId).ifPresent(entity -> {
            LocalDateTime now = nowSeoul();
            if (analysisStatus != null) {
                entity.setAnalysisStatus(analysisStatus);
            }
            if (progress != null) {
                entity.setProgress(Math.max(0, Math.min(100, progress)));
            }
            if (lastSeq != null && lastSeq > entity.getLastSeq()) {
                entity.setLastSeq(lastSeq);
            }
            if (updateError) {
                entity.setErrorCode(errorCode);
                entity.setErrorMessage(errorMessage);
            }
            if (mediaExpiresAt != null) {
                entity.setMediaExpiresAt(mediaExpiresAt);
            }
            if (markFinished && entity.getFinishedAt() == null) {
                entity.setFinishedAt(now);
            }
            entity.setUpdatedAt(now);
            sessionRepository.saveAndFlush(entity);
        });
    }

    @Transactional
    public void clearMediaPath(String sessionId) {
        sessionRepository.findById(sessionId).ifPresent(entity -> {
            entity.setMediaPath(null);
            entity.setMediaSizeBytes(null);
            entity.setUpdatedAt(nowSeoul());
            sessionRepository.saveAndFlush(entity);
        });
    }

    @Transactional
    public void markSessionExpired(String sessionId) {
        sessionRepository.findById(sessionId).ifPresent(entity -> {
            entity.setAnalysisStatus(NagagiSessionEntity.STATUS_EXPIRED);
            entity.setMediaPath(null);
            entity.setMediaSizeBytes(null);
            entity.setUpdatedAt(nowSeoul());
            sessionRepository.saveAndFlush(entity);
        });
    }

    @Transactional(readOnly = true)
    public List<NagagiSessionEntity> findInFlightSessions() {
        return sessionRepository.findByAnalysisStatusIn(
                List.of(NagagiSessionEntity.STATUS_ACCEPTED, NagagiSessionEntity.STATUS_RUNNING));
    }

    @Transactional(readOnly = true)
    public List<NagagiSessionEntity> findSessionsWithExpiredMedia() {
        return sessionRepository.findSessionsWithExpiredMedia(nowSeoul());
    }

    @Transactional(readOnly = true)
    public List<NagagiSessionEntity> findFinishedSessionsWithMediaOldestFirst() {
        return sessionRepository.findFinishedSessionsWithMediaOldestFirst();
    }

    @Transactional(readOnly = true)
    public List<NagagiSessionEntity> findSessionsEligibleForExpiration(LocalDateTime cutoff) {
        return sessionRepository.findSessionsEligibleForExpiration(cutoff);
    }

    /**
     * Python plate_confirmed 이벤트 수신 즉시 확정된 recognizedAt을 기준으로
     * 차량·회원·미출차 주차 기록 조회, 요금 스냅샷 확정(또는 재사용), FCM 요청 생성까지 단일 트랜잭션으로 처리한다.
     * - 번호판 인식만으로 출차(EXITED) 처리하지 않는다.
     * - 실제 외부 FCM 호출은 이 트랜잭션 커밋 이후 호출자가 비동기로 실행한다.
     */
    @Transactional
    public DetectionProcessOutcome recordConfirmedDetection(ConfirmedDetectionCommand cmd) {
        Optional<NagagiDetectionEntity> existingBySeq = detectionRepository
                .findBySessionIdAndSourceSeq(cmd.sessionId(), cmd.sourceSeq());
        if (existingBySeq.isPresent()) {
            return DetectionProcessOutcome.duplicate(buildDetectionItem(existingBySeq.get()));
        }
        Optional<NagagiDetectionEntity> existingByDet = detectionRepository
                .findBySessionIdAndDetectionId(cmd.sessionId(), cmd.detectionId());
        if (existingByDet.isPresent()) {
            return DetectionProcessOutcome.duplicate(buildDetectionItem(existingByDet.get()));
        }

        String normalizedPlate = normalizePlate(cmd.plateNumber());
        LocalDateTime now = nowSeoul();

        if (normalizedPlate == null) {
            NagagiDetectionEntity unreadable = detectionRepository.saveAndFlush(NagagiDetectionEntity.builder()
                    .sessionId(cmd.sessionId())
                    .detectionId(cmd.detectionId())
                    .sourceSeq(cmd.sourceSeq())
                    .plateNumber(null)
                    .recognitionStatus(NagagiDetectionEntity.RECOGNITION_UNREADABLE)
                    .videoTimeMs(cmd.videoTimeMs())
                    .confidence(cmd.confidence())
                    .recognizedAt(cmd.recognizedAt())
                    .matchErrorReason("번호판 문자열이 비어 있어 인식할 수 없습니다.")
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
            return DetectionProcessOutcome.created(buildDetectionItem(unreadable), null);
        }

        VehicleEntity vehicle = vehicleRepository.findByPlateIgnoreSpace(normalizedPlate).orElse(null);
        if (vehicle == null) {
            NagagiDetectionEntity row = detectionRepository.saveAndFlush(NagagiDetectionEntity.builder()
                    .sessionId(cmd.sessionId())
                    .detectionId(cmd.detectionId())
                    .sourceSeq(cmd.sourceSeq())
                    .plateNumber(normalizedPlate)
                    .recognitionStatus(NagagiDetectionEntity.RECOGNITION_CONFIRMED)
                    .videoTimeMs(cmd.videoTimeMs())
                    .confidence(cmd.confidence())
                    .recognizedAt(cmd.recognizedAt())
                    .matchErrorReason("등록된 차량 정보를 찾을 수 없습니다.")
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
            return DetectionProcessOutcome.created(buildDetectionItem(row), null);
        }

        Long vehicleId = vehicle.getVehicleId();
        MemberEntity ownerMember = findApprovedOwnerMember(vehicleId);
        Long memberId = ownerMember == null ? null : ownerMember.getMemberId();

        List<ParkingRecordEntity> openRecords = domainQueryRepository.findOpenRecordsWithDetails(
                cmd.branchId(), vehicleId);

        if (openRecords.isEmpty()) {
            NagagiDetectionEntity row = detectionRepository.saveAndFlush(NagagiDetectionEntity.builder()
                    .sessionId(cmd.sessionId())
                    .detectionId(cmd.detectionId())
                    .sourceSeq(cmd.sourceSeq())
                    .plateNumber(vehicle.getPlateNumber())
                    .recognitionStatus(NagagiDetectionEntity.RECOGNITION_CONFIRMED)
                    .videoTimeMs(cmd.videoTimeMs())
                    .confidence(cmd.confidence())
                    .recognizedAt(cmd.recognizedAt())
                    .vehicleId(vehicleId)
                    .memberId(memberId)
                    .matchErrorReason("담당 지점에 미출차 주차 기록이 없습니다.")
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
            return DetectionProcessOutcome.created(buildDetectionItem(row), null);
        }

        if (openRecords.size() > 1) {
            NagagiDetectionEntity row = detectionRepository.saveAndFlush(NagagiDetectionEntity.builder()
                    .sessionId(cmd.sessionId())
                    .detectionId(cmd.detectionId())
                    .sourceSeq(cmd.sourceSeq())
                    .plateNumber(vehicle.getPlateNumber())
                    .recognitionStatus(NagagiDetectionEntity.RECOGNITION_CONFIRMED)
                    .videoTimeMs(cmd.videoTimeMs())
                    .confidence(cmd.confidence())
                    .recognizedAt(cmd.recognizedAt())
                    .vehicleId(vehicleId)
                    .memberId(memberId)
                    .matchErrorReason("담당 지점에 미출차 주차 기록이 " + openRecords.size() + "건 충돌하여 자동 선택할 수 없습니다.")
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
            return DetectionProcessOutcome.created(buildDetectionItem(row), null);
        }

        // 단일 미출차 기록 확정 -> 행 잠금 후 스냅샷 조회/생성 (재스캔 시 기존 유효 스냅샷 재사용)
        ParkingRecordEntity matchedRecord = domainQueryRepository
                .findRecordByIdForUpdate(openRecords.get(0).getRecordId())
                .orElse(openRecords.get(0));

        NagagiFeeSnapshotEntity snapshot = getOrCreateFeeSnapshot(
                matchedRecord, ownerMember, cmd, now);

        int currentPaid = paymentRepository.sumDoneAmount(matchedRecord.getRecordId());
        int currentDue = Math.max(0, snapshot.getTotalFee() - currentPaid);

        Long pushRequestIdToDispatch = null;
        if (matchedRecord.getStatus() == RecordStatus.EXITING
                && matchedRecord.getExitTime() == null
                && currentDue > 0) {
            pushRequestIdToDispatch = getOrCreatePushRequest(
                    matchedRecord.getRecordId(), snapshot.getSnapshotId(), ownerMember, currentDue, now);
        }

        NagagiDetectionEntity savedDetection = detectionRepository.saveAndFlush(NagagiDetectionEntity.builder()
                .sessionId(cmd.sessionId())
                .detectionId(cmd.detectionId())
                .sourceSeq(cmd.sourceSeq())
                .plateNumber(vehicle.getPlateNumber())
                .recognitionStatus(NagagiDetectionEntity.RECOGNITION_CONFIRMED)
                .videoTimeMs(cmd.videoTimeMs())
                .confidence(cmd.confidence())
                .recognizedAt(snapshot.getRecognizedAt())
                .vehicleId(vehicleId)
                .memberId(memberId)
                .recordId(matchedRecord.getRecordId())
                .snapshotId(snapshot.getSnapshotId())
                .createdAt(now)
                .updatedAt(now)
                .build());

        DetectionItem dto = buildDetectionItemWithEntities(savedDetection, matchedRecord, snapshot);
        return DetectionProcessOutcome.created(dto, pushRequestIdToDispatch);
    }

    @Transactional
    public DetectionProcessOutcome recordUnreadableDetection(UnreadableDetectionCommand cmd) {
        Optional<NagagiDetectionEntity> existingBySeq = detectionRepository
                .findBySessionIdAndSourceSeq(cmd.sessionId(), cmd.sourceSeq());
        if (existingBySeq.isPresent()) {
            return DetectionProcessOutcome.duplicate(buildDetectionItem(existingBySeq.get()));
        }
        Optional<NagagiDetectionEntity> existingByDet = detectionRepository
                .findBySessionIdAndDetectionId(cmd.sessionId(), cmd.detectionId());
        if (existingByDet.isPresent()) {
            return DetectionProcessOutcome.duplicate(buildDetectionItem(existingByDet.get()));
        }

        LocalDateTime now = nowSeoul();
        String reason = (cmd.reason() == null || cmd.reason().isBlank())
                ? "번호판을 인식하지 못했습니다."
                : cmd.reason().trim();

        NagagiDetectionEntity row = detectionRepository.saveAndFlush(NagagiDetectionEntity.builder()
                .sessionId(cmd.sessionId())
                .detectionId(cmd.detectionId())
                .sourceSeq(cmd.sourceSeq())
                .plateNumber(null)
                .recognitionStatus(NagagiDetectionEntity.RECOGNITION_UNREADABLE)
                .videoTimeMs(cmd.videoTimeMs())
                .confidence(cmd.confidence())
                .recognizedAt(cmd.recognizedAt())
                .matchErrorReason(reason)
                .createdAt(now)
                .updatedAt(now)
                .build());

        return DetectionProcessOutcome.created(buildDetectionItem(row), null);
    }

    /**
     * 관리자 최종 출차 처리.
     * - status=EXITING AND exitTime IS NULL일 때만 허용 (미정산이어도 허용).
     * - 중복 클릭(같은/다른 requestId) 및 앱 결제 성공 자동 출차 경합을 멱등 처리하며,
     *   이미 출차된 기록의 exitTime은 덮어쓰지 않는다.
     * - 미정산 출차를 PAID로 꾸미거나 가짜 결제 행을 생성하지 않는다.
     */
    @Transactional
    public AdminExitOutcome executeAdminExit(
            LoginUser loginUser,
            String sessionId,
            String detectionId,
            String rawRequestId) {
        NagagiSessionEntity session = requireOwnedSession(loginUser, sessionId);
        if (rawRequestId == null || rawRequestId.isBlank()) {
            throw NagagiException.badRequest("INVALID_REQUEST_ID", "requestId가 필요합니다.");
        }
        String requestId = rawRequestId.trim();
        if (requestId.length() > 64) {
            throw NagagiException.badRequest("INVALID_REQUEST_ID", "requestId 길이가 64자를 초과했습니다.");
        }

        NagagiDetectionEntity detection = detectionRepository
                .findBySessionIdAndDetectionId(session.getSessionId(), detectionId)
                .orElseThrow(() -> NagagiException.notFound(
                        "DETECTION_NOT_FOUND", "해당 세션에서 번호판 인식 행을 찾을 수 없습니다."));

        if (detection.getRecordId() == null) {
            throw NagagiException.conflict(
                    "RECORD_NOT_MATCHED",
                    detection.getMatchErrorReason() != null
                            ? detection.getMatchErrorReason()
                            : "연결된 미출차 주차 기록이 없어 출차 처리할 수 없습니다.");
        }

        Optional<NagagiExitIdempotencyEntity> existingIdem = exitIdempotencyRepository
                .findByAdminIdAndSessionIdAndDetectionIdAndRequestId(
                        session.getAdminId(), session.getSessionId(), detectionId, requestId);
        if (existingIdem.isPresent()) {
            return new AdminExitOutcome(buildDetectionItem(detection), false);
        }

        Long recordId = detection.getRecordId();
        ParkingRecordEntity record = domainQueryRepository.findRecordByIdForUpdate(recordId)
                .orElseThrow(() -> NagagiException.notFound("RECORD_NOT_FOUND", "주차 기록을 찾을 수 없습니다."));
        accessChecker.checkAdminBranch(loginUser, record.getBranch().getBranchId());

        // 이미 출차 완료된 기록(중복 클릭 또는 앱 결제 성공 자동 출차 선행) -> exitTime 보존 + 멱등 반환
        if (record.getExitTime() != null || record.getStatus() == RecordStatus.EXITED) {
            saveExitIdempotencyIgnoreDuplicate(session.getAdminId(), sessionId, detectionId, requestId, recordId);
            return new AdminExitOutcome(buildDetectionItem(detection), false);
        }

        // 관리자 출차는 EXITING 상태일 때만 허용
        if (record.getStatus() != RecordStatus.EXITING) {
            throw NagagiException.conflict(
                    "INVALID_RECORD_STATUS",
                    "출차 진행 중(EXITING) 상태의 차량만 관리자 출차할 수 있습니다. (현재 상태: " + record.getStatus().name() + ")",
                    Map.of("recordId", recordId, "recordStatus", record.getStatus().name()));
        }

        LocalDateTime now = nowSeoul();
        int paidAmount = paymentRepository.sumDoneAmount(recordId);

        NagagiFeeSnapshotEntity snapshot = loadSnapshot(detection, recordId);
        int finalFee;
        if (snapshot != null) {
            finalFee = snapshot.getTotalFee();
        } else {
            MemberEntity owner = findApprovedOwnerMember(record.getVehicle().getVehicleId());
            FeeCalculationResult calc = feeAdapter.calculateAt(record, owner, now);
            finalFee = calc.totalFee();
        }

        PaymentState paymentState = NagagiFeeCalculatorAdapter.resolveFinalPaymentState(finalFee, paidAmount);

        // 과거 주차 위치 이력(record.seat)은 유지한다.
        // EXITING이지만 만약 차량 현재 위치가 같은 면에 남아 있고 다른 차량이 미사용 중이면 안전하게 해제한다.
        releaseVehicleSeatIfStillLinkedToHistoricalSeat(record, now);

        record.setStatus(RecordStatus.EXITED);
        record.setExitTime(now);
        record.setFeeAmount(finalFee);
        record.setPaymentState(paymentState);
        parkingRecordRepository.saveAndFlush(record);

        saveExitIdempotencyIgnoreDuplicate(session.getAdminId(), sessionId, detectionId, requestId, recordId);

        Long branchId = record.getBranch().getBranchId();
        publishAfterCommit(new NagagiRecordStateChangedEvent(recordId, branchId, "ADMIN_EXIT"));

        NotificationService notificationService = notificationServiceProvider.getIfAvailable();
        if (notificationService != null) {
            notificationService.signalBranchAdmins(branchId, NotificationService.PARKING_CHANGED);
        }

        DetectionItem updatedItem = buildDetectionItemWithEntities(detection, record, snapshot);
        return new AdminExitOutcome(updatedItem, true);
    }

    @Transactional(readOnly = true)
    public List<DetectionItem> loadDetectionItems(String sessionId) {
        List<NagagiDetectionEntity> rows = detectionRepository.findAllBySessionIdOrderByIdAsc(sessionId);
        List<DetectionItem> items = new ArrayList<>(rows.size());
        for (NagagiDetectionEntity row : rows) {
            items.add(buildDetectionItem(row));
        }
        return items;
    }

    @Transactional(readOnly = true)
    public List<SessionDetectionProjection> findDetectionsByRecordId(Long recordId) {
        List<NagagiDetectionEntity> rows = detectionRepository.findAllByRecordId(recordId);
        List<SessionDetectionProjection> result = new ArrayList<>(rows.size());
        for (NagagiDetectionEntity row : rows) {
            result.add(new SessionDetectionProjection(row.getSessionId(), buildDetectionItem(row)));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public DetectionItem buildDetectionItem(NagagiDetectionEntity row) {
        ParkingRecordEntity record = row.getRecordId() == null
                ? null
                : parkingRecordRepository.findById(row.getRecordId()).orElse(null);
        NagagiFeeSnapshotEntity snapshot = loadSnapshot(row, row.getRecordId());
        return buildDetectionItemWithEntities(row, record, snapshot);
    }

    private DetectionItem buildDetectionItemWithEntities(
            NagagiDetectionEntity row,
            ParkingRecordEntity record,
            NagagiFeeSnapshotEntity snapshot) {
        if (NagagiDetectionEntity.RECOGNITION_UNREADABLE.equals(row.getRecognitionStatus())) {
            String reason = row.getMatchErrorReason() != null
                    ? row.getMatchErrorReason()
                    : "번호판을 인식하지 못했습니다.";
            return new DetectionItem(
                    row.getDetectionId(),
                    null,
                    row.getRecognitionStatus(),
                    row.getVideoTimeMs(),
                    row.getRecognizedAt(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    NagagiPushRequestEntity.STATUS_NOT_REQUIRED,
                    false,
                    reason);
        }

        if (record == null) {
            String reason = row.getMatchErrorReason() != null
                    ? row.getMatchErrorReason()
                    : "담당 지점에 미출차 주차 기록이 없습니다.";
            return new DetectionItem(
                    row.getDetectionId(),
                    row.getPlateNumber(),
                    row.getRecognitionStatus(),
                    row.getVideoTimeMs(),
                    row.getRecognizedAt(),
                    row.getVehicleId(),
                    row.getMemberId(),
                    row.getRecordId(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    NagagiPushRequestEntity.STATUS_NOT_REQUIRED,
                    false,
                    reason);
        }

        Long recordId = record.getRecordId();
        int paidAmount = paymentRepository.sumDoneAmount(recordId);

        Integer totalFee;
        Integer amountDue;
        Long parkedMinutes;
        Long freeMinutes;
        LocalDateTime effectiveRecognizedAt = row.getRecognizedAt();

        if (snapshot != null) {
            effectiveRecognizedAt = snapshot.getRecognizedAt();
            parkedMinutes = snapshot.getParkedMinutes();
            freeMinutes = snapshot.getFreeMinutes();
            totalFee = snapshot.getTotalFee();
            amountDue = Math.max(0, totalFee - paidAmount);
        } else if (record.getFeeAmount() != null) {
            parkedMinutes = null;
            freeMinutes = null;
            totalFee = record.getFeeAmount();
            amountDue = Math.max(0, totalFee - paidAmount);
        } else {
            parkedMinutes = null;
            freeMinutes = null;
            totalFee = null;
            amountDue = null;
        }

        PaymentState paymentState;
        if (record.getExitTime() != null) {
            int finalFee = record.getFeeAmount() != null
                    ? record.getFeeAmount()
                    : (totalFee != null ? totalFee : 0);
            paymentState = NagagiFeeCalculatorAdapter.resolveFinalPaymentState(finalFee, paidAmount);
            totalFee = finalFee;
            amountDue = Math.max(0, finalFee - paidAmount);
        } else if (totalFee != null) {
            paymentState = NagagiFeeCalculatorAdapter.resolvePaymentState(amountDue, paidAmount);
        } else {
            paymentState = record.getPaymentState();
        }

        String pushStatus = resolvePushStatus(recordId, snapshot);

        boolean canExit;
        String blockReason;
        if (record.getExitTime() != null || record.getStatus() == RecordStatus.EXITED) {
            canExit = false;
            blockReason = "이미 출차 완료된 차량입니다.";
        } else if (record.getStatus() != RecordStatus.EXITING) {
            canExit = false;
            blockReason = "출차 진행 중(EXITING) 상태의 차량만 출차할 수 있습니다. (현재: " + record.getStatus().name() + ")";
        } else {
            canExit = true;
            blockReason = null;
        }

        return new DetectionItem(
                row.getDetectionId(),
                row.getPlateNumber(),
                row.getRecognitionStatus(),
                row.getVideoTimeMs(),
                effectiveRecognizedAt,
                row.getVehicleId(),
                row.getMemberId(),
                recordId,
                record.getStatus().name(),
                record.getEntryTime(),
                record.getExitTime(),
                parkedMinutes,
                freeMinutes,
                totalFee,
                paidAmount,
                amountDue,
                paymentState.name(),
                pushStatus,
                canExit,
                blockReason);
    }

    private NagagiFeeSnapshotEntity getOrCreateFeeSnapshot(
            ParkingRecordEntity record,
            MemberEntity ownerMember,
            ConfirmedDetectionCommand cmd,
            LocalDateTime now) {
        Optional<NagagiFeeSnapshotEntity> existing = snapshotRepository.findByRecordIdForUpdate(record.getRecordId())
                .or(() -> snapshotRepository.findByRecordId(record.getRecordId()));
        if (existing.isPresent()) {
            return existing.get();
        }

        FeeCalculationResult calc = feeAdapter.calculateAt(record, ownerMember, cmd.recognizedAt());
        try {
            return snapshotRepository.saveAndFlush(NagagiFeeSnapshotEntity.builder()
                    .recordId(record.getRecordId())
                    .branchId(record.getBranch().getBranchId())
                    .vehicleId(record.getVehicle().getVehicleId())
                    .memberId(ownerMember == null ? null : ownerMember.getMemberId())
                    .plateNumber(record.getVehicle().getPlateNumber())
                    .recognizedAt(cmd.recognizedAt())
                    .entryTime(record.getEntryTime())
                    .calculatedAt(calc.effectiveCalcAt())
                    .parkedMinutes(calc.feeDto().getParkedMinutes())
                    .freeMinutes(calc.feeDto().getFreeMinutes())
                    .chargedMinutes(calc.feeDto().getChargedMinutes())
                    .totalFee(calc.totalFee())
                    .initialPaidAmount(calc.alreadyPaid())
                    .initialAmountDue(calc.amountDue())
                    .firstSessionId(cmd.sessionId())
                    .firstDetectionId(cmd.detectionId())
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
        } catch (DataIntegrityViolationException race) {
            return snapshotRepository.findByRecordId(record.getRecordId()).orElseThrow(() -> race);
        }
    }

    /**
     * 동일 (recordId, snapshotId)에 대해 FCM 요청을 최초 1회만 생성한다.
     * 이미 생성된 요청이 있으면 재사용하고 신규 발송 대상(null)을 반환해 중복 발송을 방지한다.
     */
    private Long getOrCreatePushRequest(
            Long recordId,
            Long snapshotId,
            MemberEntity ownerMember,
            int currentDue,
            LocalDateTime now) {
        Optional<NagagiPushRequestEntity> existing = pushRequestRepository
                .findByRecordIdAndSnapshotId(recordId, snapshotId);
        if (existing.isPresent()) {
            return null;
        }

        if (ownerMember == null || ownerMember.getStatus() == MemberStatus.WITHDRAWN) {
            savePushRequestIgnoreRace(NagagiPushRequestEntity.builder()
                    .recordId(recordId)
                    .snapshotId(snapshotId)
                    .memberId(null)
                    .amountDueAtRequest(currentDue)
                    .status(NagagiPushRequestEntity.STATUS_NO_MEMBER)
                    .totalDevices(0)
                    .createdAt(now)
                    .updatedAt(now)
                    .completedAt(now)
                    .build());
            return null;
        }

        List<PushInstallationEntity> devices = domainQueryRepository
                .findPushInstallationsByMemberId(ownerMember.getMemberId());
        if (devices == null || devices.isEmpty()) {
            savePushRequestIgnoreRace(NagagiPushRequestEntity.builder()
                    .recordId(recordId)
                    .snapshotId(snapshotId)
                    .memberId(ownerMember.getMemberId())
                    .amountDueAtRequest(currentDue)
                    .status(NagagiPushRequestEntity.STATUS_NO_DEVICE)
                    .totalDevices(0)
                    .createdAt(now)
                    .updatedAt(now)
                    .completedAt(now)
                    .build());
            return null;
        }

        NagagiPushRequestEntity created = savePushRequestIgnoreRace(NagagiPushRequestEntity.builder()
                .recordId(recordId)
                .snapshotId(snapshotId)
                .memberId(ownerMember.getMemberId())
                .amountDueAtRequest(currentDue)
                .status(NagagiPushRequestEntity.STATUS_PENDING)
                .totalDevices(devices.size())
                .createdAt(now)
                .updatedAt(now)
                .build());
        if (created == null) {
            return null;
        }

        for (PushInstallationEntity device : devices) {
            pushDeliveryRepository.saveAndFlush(NagagiPushDeliveryEntity.builder()
                    .pushRequestId(created.getPushRequestId())
                    .installationId(device.getInstallationId())
                    .memberId(ownerMember.getMemberId())
                    .platform(device.getPlatform().name())
                    .status(NagagiPushDeliveryEntity.STATUS_PENDING)
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
        }
        return created.getPushRequestId();
    }

    private NagagiPushRequestEntity savePushRequestIgnoreRace(NagagiPushRequestEntity entity) {
        try {
            return pushRequestRepository.saveAndFlush(entity);
        } catch (DataIntegrityViolationException duplicate) {
            return null;
        }
    }

    private String resolvePushStatus(Long recordId, NagagiFeeSnapshotEntity snapshot) {
        if (snapshot != null) {
            Optional<NagagiPushRequestEntity> bySnap = pushRequestRepository
                    .findByRecordIdAndSnapshotId(recordId, snapshot.getSnapshotId());
            if (bySnap.isPresent()) {
                return bySnap.get().getStatus();
            }
        }
        return pushRequestRepository.findFirstByRecordIdOrderByPushRequestIdDesc(recordId)
                .map(NagagiPushRequestEntity::getStatus)
                .orElse(NagagiPushRequestEntity.STATUS_NOT_REQUIRED);
    }

    private NagagiFeeSnapshotEntity loadSnapshot(NagagiDetectionEntity row, Long recordId) {
        if (row.getSnapshotId() != null) {
            Optional<NagagiFeeSnapshotEntity> byId = snapshotRepository.findById(row.getSnapshotId());
            if (byId.isPresent()) {
                return byId.get();
            }
        }
        return recordId == null ? null : snapshotRepository.findByRecordId(recordId).orElse(null);
    }

    private MemberEntity findApprovedOwnerMember(Long vehicleId) {
        List<RegisterEntity> registers = domainQueryRepository.findApprovedRegistersByVehicleId(vehicleId);
        if (registers == null || registers.isEmpty()) {
            return null;
        }
        for (RegisterEntity reg : registers) {
            MemberEntity member = reg.getMember();
            if (member != null && member.getStatus() != MemberStatus.WITHDRAWN) {
                return member;
            }
        }
        return null;
    }

    private void releaseVehicleSeatIfStillLinkedToHistoricalSeat(ParkingRecordEntity record, LocalDateTime now) {
        SeatEntity recordSeat = record.getSeat();
        if (recordSeat == null) {
            return;
        }
        Long vehicleId = record.getVehicle().getVehicleId();
        VehicleEntity vehicle = vehicleRepository.findByIdForUpdate(vehicleId).orElse(record.getVehicle());
        if (vehicle.getSeat() == null || !vehicle.getSeat().getSeatId().equals(recordSeat.getSeatId())) {
            return;
        }
        SeatEntity lockedSeat = seatRepository.findByIdForUpdate(recordSeat.getSeatId()).orElse(null);
        if (lockedSeat == null) {
            return;
        }
        boolean stillInUseByOther = parkingRecordRepository.findOpenRecordsBySeat(lockedSeat.getSeatId()).stream()
                .anyMatch(other -> !other.getRecordId().equals(record.getRecordId()))
                || vehicleRepository.existsBySeat_SeatIdAndVehicleIdNot(lockedSeat.getSeatId(), vehicleId);
        ParkingStateTransitions.release(vehicle, lockedSeat, now, stillInUseByOther);
        vehicleRepository.saveAndFlush(vehicle);
        seatRepository.saveAndFlush(lockedSeat);
    }

    private void saveExitIdempotencyIgnoreDuplicate(
            Long adminId, String sessionId, String detectionId, String requestId, Long recordId) {
        try {
            exitIdempotencyRepository.saveAndFlush(NagagiExitIdempotencyEntity.builder()
                    .adminId(adminId)
                    .sessionId(sessionId)
                    .detectionId(detectionId)
                    .requestId(requestId)
                    .recordId(recordId)
                    .createdAt(nowSeoul())
                    .build());
        } catch (DataIntegrityViolationException ignored) {
        }
    }

    private void publishAfterCommit(NagagiRecordStateChangedEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    eventPublisher.publishEvent(event);
                }
            });
        } else {
            eventPublisher.publishEvent(event);
        }
    }

    private static String normalizePlate(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.replaceAll("\\s+", "").trim();
        return normalized.isEmpty() ? null : normalized;
    }

    public record AuthorizedAdminBranch(Long adminId, Long branchId) {
    }

    public record ConfirmedDetectionCommand(
            String sessionId,
            Long branchId,
            long sourceSeq,
            String detectionId,
            String plateNumber,
            Long videoTimeMs,
            Double confidence,
            LocalDateTime recognizedAt) {
    }

    public record UnreadableDetectionCommand(
            String sessionId,
            long sourceSeq,
            String detectionId,
            Long videoTimeMs,
            Double confidence,
            String reason,
            LocalDateTime recognizedAt) {
    }

    public record DetectionProcessOutcome(
            boolean duplicate,
            DetectionItem item,
            Long pushRequestIdToDispatch) {

        static DetectionProcessOutcome duplicate(DetectionItem item) {
            return new DetectionProcessOutcome(true, item, null);
        }

        static DetectionProcessOutcome created(DetectionItem item, Long pushRequestIdToDispatch) {
            return new DetectionProcessOutcome(false, item, pushRequestIdToDispatch);
        }
    }

    public record AdminExitOutcome(DetectionItem detection, boolean newlyExited) {
    }

    public record SessionDetectionProjection(String sessionId, DetectionItem detection) {
    }
}
