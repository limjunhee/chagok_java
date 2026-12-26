package com.example.chagok.admin.service;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chagok.admin.config.WookAdminConfig;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.CreateRecipientSetRequest;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.CreateSendRequest;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.DeviceDeliveryResult;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.FrozenDeviceSnapshot;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.FrozenMemberSnapshot;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.MemberDeliveryResult;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.NoticeMemberItem;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.NoticeMemberPageResponse;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.RecipientSetResponse;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.SendAcceptedResponse;
import com.example.chagok.admin.model.dto.WookBulkNoticeDtos.SendStatusResponse;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.repository.WookBulkNoticeRepository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;
import com.example.chagok.notification.model.entity.PushSendLogEntity;
import com.example.chagok.notification.repository.PushInstallationRepository;
import com.example.chagok.notification.repository.PushSendLogRepository;
import com.example.chagok.notification.service.FirebasePushSender;
import com.example.chagok.notification.service.MemberPushInstallationService;

/**
 * 관리자 공지 FCM 발송 서비스 (단순화 구조).
 * - 기존 push_installation + 공용 push_send_log 테이블 1개만 사용.
 * - 수신자 집합/발송 배치 상태는 서버 메모리에 보관하고, 기기별 실제 발송 결과는 push_send_log에 기록.
 * - 여러 회원 동시 발송은 병렬 스레드풀로 처리한다.
 */
@Slf4j
@Service
public class WookBulkNoticeService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_TITLE_LENGTH = 100;
    private static final int MAX_BODY_LENGTH = 500;
    private static final Duration RECIPIENT_SET_TTL = Duration.ofMinutes(30);
    private static final int MAX_CACHED_SETS = 200;
    private static final int MAX_CACHED_BATCHES = 200;
    private static final Set<String> VALID_DEVICE_REGISTRATIONS = Set.of("ALL", "REGISTERED", "UNREGISTERED");
    private static final Set<String> VALID_PLATFORMS = Set.of("ALL", "ANDROID", "WEB");

    private final AccessChecker accessChecker;
    private final WookBulkNoticeRepository noticeRepository;
    private final MemberRepository memberRepository;
    private final PushInstallationRepository pushInstallationRepository;
    private final PushSendLogRepository pushSendLogRepository;
    private final MemberPushInstallationService memberPushInstallationService;
    private final Clock clock;
    private final ExecutorService sendExecutor;

    private final ConcurrentHashMap<String, InMemoryRecipientSet> recipientSets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, InMemorySendBatch> sendBatches = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> sendIdByAdminRequest = new ConcurrentHashMap<>();

    public WookBulkNoticeService(
            AccessChecker accessChecker,
            WookBulkNoticeRepository noticeRepository,
            MemberRepository memberRepository,
            PushInstallationRepository pushInstallationRepository,
            PushSendLogRepository pushSendLogRepository,
            MemberPushInstallationService memberPushInstallationService,
            Clock clock) {
        this.accessChecker = accessChecker;
        this.noticeRepository = noticeRepository;
        this.memberRepository = memberRepository;
        this.pushInstallationRepository = pushInstallationRepository;
        this.pushSendLogRepository = pushSendLogRepository;
        this.memberPushInstallationService = memberPushInstallationService;
        this.clock = clock;

        AtomicInteger seq = new AtomicInteger(1);
        this.sendExecutor = Executors.newFixedThreadPool(4, runnable -> {
            Thread t = new Thread(runnable, "notice-fcm-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    @Transactional(readOnly = true)
    public NoticeMemberPageResponse getMembers(LoginUser loginUser, String keyword, int page, int size) {
        return getMembers(loginUser, keyword, "ALL", "ALL", page, size);
    }

    @Transactional(readOnly = true)
    public NoticeMemberPageResponse getMembers(
            LoginUser loginUser,
            String keyword,
            String deviceRegistration,
            String platform,
            int page,
            int size) {
        accessChecker.findAdmin(loginUser);
        validatePagination(page, size);

        MemberSearchFilter filter = resolveMemberFilter(keyword, deviceRegistration, platform);
        PageRequest pageable = PageRequest.of(page, size);
        Page<MemberEntity> memberPage = noticeRepository.findFilteredSelectableMembersPage(
                MemberStatus.WITHDRAWN,
                filter.hasKeyword(),
                filter.pattern(),
                filter.deviceRegistration(),
                filter.filterByPlatform(),
                filter.platformEnum(),
                pageable);

        List<MemberEntity> members = memberPage.getContent();
        Map<Long, Long> counts = new HashMap<>();
        if (!members.isEmpty()) {
            List<Long> memberIds = members.stream().map(MemberEntity::getMemberId).toList();
            List<Object[]> rows = noticeRepository.countInstallationsByMemberIds(memberIds);
            if (rows != null) {
                for (Object[] row : rows) {
                    counts.put((Long) row[0], ((Number) row[1]).longValue());
                }
            }
        }

        List<NoticeMemberItem> items = members.stream()
                .map(m -> new NoticeMemberItem(
                        m.getMemberId(),
                        m.getName(),
                        m.getLoginId(),
                        counts.getOrDefault(m.getMemberId(), 0L)))
                .toList();

        return new NoticeMemberPageResponse(
                items,
                items,
                memberPage.getNumber(),
                memberPage.getNumber(),
                memberPage.getSize(),
                memberPage.getTotalElements(),
                memberPage.getTotalPages(),
                memberPage.isFirst(),
                memberPage.isLast(),
                memberPushInstallationService.isPushEnabled());
    }

    @Transactional(readOnly = true)
    public RecipientSetResponse createRecipientSet(LoginUser loginUser, CreateRecipientSetRequest request) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        if (request == null || request.selectionMode() == null || request.selectionMode().isBlank()) {
            throw WookAdminApiException.badRequest(
                    "INVALID_SELECTION_MODE", "selectionMode는 EXPLICIT 또는 ALL_FILTERED여야 합니다.");
        }

        String mode = request.selectionMode().trim().toUpperCase(Locale.ROOT);
        MemberSearchFilter filter = resolveMemberFilter(
                request.keyword(), request.deviceRegistration(), request.platform());
        List<MemberEntity> selectedMembers;

        switch (mode) {
            case "EXPLICIT" -> {
                List<Long> rawIds = request.memberIds();
                if (rawIds == null || rawIds.isEmpty()) {
                    throw WookAdminApiException.badRequest(
                            "EMPTY_MEMBER_IDS", "EXPLICIT 모드에서는 1명 이상의 회원을 선택해야 합니다.");
                }
                LinkedHashSet<Long> uniqueIds = new LinkedHashSet<>();
                for (Long id : rawIds) {
                    if (id == null) {
                        throw WookAdminApiException.badRequest("INVALID_MEMBER_ID", "유효하지 않은 memberId가 포함되어 있습니다.");
                    }
                    uniqueIds.add(id);
                }
                List<MemberEntity> found = noticeRepository.findMembersByIds(List.copyOf(uniqueIds));
                Map<Long, MemberEntity> foundById = new LinkedHashMap<>();
                for (MemberEntity m : found) {
                    if (m.getStatus() != MemberStatus.WITHDRAWN) {
                        foundById.put(m.getMemberId(), m);
                    }
                }
                if (foundById.size() != uniqueIds.size()) {
                    throw WookAdminApiException.badRequest(
                            "INVALID_MEMBER_SELECTION", "존재하지 않거나 탈퇴한 회원이 포함되어 있습니다.");
                }
                selectedMembers = new ArrayList<>(foundById.values());
            }
            case "ALL_FILTERED" -> {
                List<MemberEntity> matched = noticeRepository.findAllFilteredSelectableMembers(
                        MemberStatus.WITHDRAWN,
                        filter.hasKeyword(),
                        filter.pattern(),
                        filter.deviceRegistration(),
                        filter.filterByPlatform(),
                        filter.platformEnum());
                Set<Long> excluded = new LinkedHashSet<>();
                if (request.excludedMemberIds() != null) {
                    for (Long id : request.excludedMemberIds()) {
                        if (id != null) {
                            excluded.add(id);
                        }
                    }
                }
                selectedMembers = matched.stream()
                        .filter(m -> !excluded.contains(m.getMemberId()))
                        .toList();
            }
            default -> throw WookAdminApiException.badRequest(
                    "INVALID_SELECTION_MODE", "selectionMode는 EXPLICIT 또는 ALL_FILTERED여야 합니다.");
        }

        if (selectedMembers.isEmpty()) {
            throw WookAdminApiException.badRequest("EMPTY_RECIPIENT_SET", "선택된 발송 대상 회원이 없습니다.");
        }

        List<Long> selectedMemberIds = selectedMembers.stream().map(MemberEntity::getMemberId).toList();
        List<PushInstallationEntity> allInstallations =
                noticeRepository.findAllInstallationsByMemberIds(selectedMemberIds);

        Map<Long, List<FrozenDeviceSnapshot>> devicesByMemberId = new HashMap<>();
        Set<UUID> seenInstallations = new LinkedHashSet<>();
        if (allInstallations != null) {
            for (PushInstallationEntity inst : allInstallations) {
                if (inst.getInstallationId() != null && seenInstallations.add(inst.getInstallationId())) {
                    devicesByMemberId.computeIfAbsent(inst.getMemberId(), k -> new ArrayList<>())
                            .add(new FrozenDeviceSnapshot(inst.getInstallationId(), inst.getPlatform()));
                }
            }
        }

        List<FrozenMemberSnapshot> snapshots = new ArrayList<>(selectedMembers.size());
        int targetDeviceCount = 0;
        int noDeviceMemberCount = 0;
        for (MemberEntity member : selectedMembers) {
            List<FrozenDeviceSnapshot> devices =
                    List.copyOf(devicesByMemberId.getOrDefault(member.getMemberId(), List.of()));
            if (devices.isEmpty()) {
                noDeviceMemberCount++;
            } else {
                targetDeviceCount += devices.size();
            }
            snapshots.add(new FrozenMemberSnapshot(
                    member.getMemberId(), member.getName(), member.getLoginId(), devices));
        }

        LocalDateTime now = nowSeoul();
        LocalDateTime expiresAt = now.plus(RECIPIENT_SET_TTL);
        String recipientSetId = UUID.randomUUID().toString();

        pruneOldEntries();
        recipientSets.put(recipientSetId, new InMemoryRecipientSet(
                recipientSetId,
                admin.getAdminId(),
                List.copyOf(snapshots),
                targetDeviceCount,
                noDeviceMemberCount,
                expiresAt));

        return new RecipientSetResponse(
                recipientSetId,
                snapshots.size(),
                targetDeviceCount,
                noDeviceMemberCount,
                toSeoulOffset(expiresAt));
    }

    public SendAcceptedResponse createSend(LoginUser loginUser, CreateSendRequest request) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        if (request == null) {
            throw WookAdminApiException.badRequest("INVALID_REQUEST", "발송 요청 본문이 필요합니다.");
        }
        String requestId = parseUuid(request.requestId(), "requestId");
        if (request.recipientSetId() == null || request.recipientSetId().isBlank()) {
            throw WookAdminApiException.badRequest("INVALID_RECIPIENT_SET_ID", "recipientSetId가 필요합니다.");
        }
        String recipientSetId = request.recipientSetId().trim();
        String title = validateText(request.title(), "제목", MAX_TITLE_LENGTH);
        String body = validateText(request.body(), "내용", MAX_BODY_LENGTH);
        String requestHash = sha256(recipientSetId + "\n" + title + "\n" + body);

        String idemKey = admin.getAdminId() + ":" + requestId;
        String existingSendId = sendIdByAdminRequest.get(idemKey);
        if (existingSendId != null) {
            InMemorySendBatch existing = sendBatches.get(existingSendId);
            if (existing != null) {
                if (!existing.requestHash.equals(requestHash)) {
                    throw WookAdminApiException.conflict(
                            "REQUEST_ID_CONFLICT", "같은 requestId로 서로 다른 공지 발송 요청을 보낼 수 없습니다.");
                }
                return new SendAcceptedResponse(existing.sendId, existing.state);
            }
        }

        InMemoryRecipientSet recipientSet = recipientSets.get(recipientSetId);
        if (recipientSet == null) {
            throw WookAdminApiException.notFound("RECIPIENT_SET_NOT_FOUND", "발송 대상 집합을 찾을 수 없습니다.");
        }
        if (!recipientSet.adminId.equals(admin.getAdminId())) {
            throw WookAdminApiException.forbidden("FORBIDDEN", "다른 관리자가 생성한 발송 대상 집합은 사용할 수 없습니다.");
        }
        if (!recipientSet.expiresAt.isAfter(nowSeoul())) {
            throw WookAdminApiException.conflict(
                    "RECIPIENT_SET_EXPIRED", "발송 대상 집합의 유효기간이 만료되었습니다. 대상을 다시 확정해 주세요.");
        }
        if (!memberPushInstallationService.isPushEnabled()) {
            throw new WookAdminApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "FIREBASE_DISABLED",
                    "Firebase 발송이 비활성화되어 있습니다. 서버 설정을 확인해 주세요.");
        }

        String sendId = UUID.randomUUID().toString();
        InMemorySendBatch batch = new InMemorySendBatch(
                sendId,
                admin.getAdminId(),
                requestHash,
                recipientSet.members,
                recipientSet.targetDeviceCount,
                recipientSet.noDeviceMemberCount);

        sendBatches.put(sendId, batch);
        sendIdByAdminRequest.put(idemKey, sendId);

        if (recipientSet.targetDeviceCount == 0) {
            batch.state = "COMPLETED";
            return new SendAcceptedResponse(sendId, "COMPLETED");
        }

        // 여러 회원 기기에 병렬 발송 후 단일 push_send_log 테이블에 결과 저장
        List<CompletableFuture<Void>> futures = new ArrayList<>(recipientSet.targetDeviceCount);
        for (FrozenMemberSnapshot member : recipientSet.members) {
            for (FrozenDeviceSnapshot device : member.devices()) {
                futures.add(CompletableFuture.runAsync(
                        () -> dispatchAndLog(batch, member, device, title, body),
                        sendExecutor));
            }
        }
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        batch.state = "COMPLETED";

        return new SendAcceptedResponse(sendId, batch.state);
    }

    @Transactional(readOnly = true)
    public SendStatusResponse getSendStatus(LoginUser loginUser, String sendId, int page, int size) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        validatePagination(page, size);

        InMemorySendBatch batch = sendBatches.get(sendId);
        if (batch == null) {
            throw WookAdminApiException.notFound("SEND_JOB_NOT_FOUND", "공지 발송 작업을 찾을 수 없습니다.");
        }
        if (!batch.adminId.equals(admin.getAdminId())) {
            throw WookAdminApiException.forbidden("FORBIDDEN", "다른 관리자의 공지 발송 결과는 조회할 수 없습니다.");
        }

        int totalElements = batch.members.size();
        int fromIdx = Math.min(page * size, totalElements);
        int toIdx = Math.min(fromIdx + size, totalElements);
        List<FrozenMemberSnapshot> pageMembers = batch.members.subList(fromIdx, toIdx);

        List<MemberDeliveryResult> memberResults = new ArrayList<>(pageMembers.size());
        for (FrozenMemberSnapshot member : pageMembers) {
            List<DeviceDeliveryResult> devices =
                    List.copyOf(batch.resultsByMemberId.getOrDefault(member.memberId(), List.of()));
            memberResults.add(new MemberDeliveryResult(
                    member.memberId(),
                    member.name(),
                    member.loginId(),
                    summarizeMemberStatus(devices),
                    devices));
        }

        return new SendStatusResponse(
                batch.sendId,
                batch.state,
                batch.members.size(),
                batch.targetDeviceCount,
                batch.acceptedCount.get(),
                batch.failedCount.get(),
                batch.skippedCount.get(),
                batch.unknownCount.get(),
                batch.noDeviceMemberCount,
                memberResults,
                page,
                size,
                totalElements);
    }

    private void dispatchAndLog(
            InMemorySendBatch batch,
            FrozenMemberSnapshot memberSnapshot,
            FrozenDeviceSnapshot deviceSnapshot,
            String title,
            String body) {
        String status;
        String errorCode = null;
        String errorMessage = null;
        UUID logInstallationId = deviceSnapshot.installationId();

        MemberEntity member = memberRepository.findById(memberSnapshot.memberId()).orElse(null);
        if (member == null || member.getStatus() == MemberStatus.WITHDRAWN) {
            status = PushSendLogEntity.STATUS_SKIPPED;
            errorCode = "MEMBER_WITHDRAWN";
            errorMessage = "탈퇴하거나 존재하지 않는 회원입니다.";
            logInstallationId = null;
        } else {
            PushInstallationEntity installation = pushInstallationRepository
                    .findById(deviceSnapshot.installationId())
                    .orElse(null);
            if (installation == null) {
                status = PushSendLogEntity.STATUS_SKIPPED;
                errorCode = "DEVICE_DELETED";
                errorMessage = "삭제된 기기입니다.";
                logInstallationId = null;
            } else if (!installation.getMemberId().equals(memberSnapshot.memberId())) {
                status = PushSendLogEntity.STATUS_SKIPPED;
                errorCode = "DEVICE_OWNER_CHANGED";
                errorMessage = "기기 소유자가 변경되어 발송을 건너뛰었습니다.";
            } else {
                try {
                    FirebasePushSender.SendResult result =
                            memberPushInstallationService.dispatchRawMessage(installation, title, body);
                    switch (result) {
                        case ACCEPTED -> status = PushSendLogEntity.STATUS_ACCEPTED;
                        case UNREGISTERED -> {
                            status = PushSendLogEntity.STATUS_FAILED;
                            errorCode = "FCM_UNREGISTERED";
                            errorMessage = "Firebase에 등록되지 않은 기기입니다.";
                            // UNREGISTERED는 push_installation에서 방금 삭제되었으므로 FK 충돌 방지를 위해 null 기록
                            logInstallationId = null;
                        }
                        case TEMPORARY_FAILURE -> {
                            status = PushSendLogEntity.STATUS_FAILED;
                            errorCode = "FCM_TEMPORARY_FAILURE";
                            errorMessage = "일시적인 푸시 발송 오류가 발생했습니다.";
                        }
                        case DISABLED -> {
                            status = PushSendLogEntity.STATUS_FAILED;
                            errorCode = "FIREBASE_DISABLED";
                            errorMessage = "Firebase 발송이 비활성화되어 있습니다.";
                        }
                        case FAILED -> {
                            status = PushSendLogEntity.STATUS_FAILED;
                            errorCode = "FCM_REJECTED";
                            errorMessage = "Firebase가 푸시 발송을 거부했습니다.";
                        }
                        default -> {
                            status = PushSendLogEntity.STATUS_UNKNOWN;
                            errorCode = "DELIVERY_UNKNOWN";
                            errorMessage = "발송 결과를 확인할 수 없습니다.";
                        }
                    }
                } catch (Throwable unexpected) {
                    log.warn("Notice FCM dispatch failed memberId={} installationId={}",
                            memberSnapshot.memberId(), deviceSnapshot.installationId());
                    status = PushSendLogEntity.STATUS_UNKNOWN;
                    errorCode = "DELIVERY_UNKNOWN";
                    errorMessage = "발송 결과를 확인할 수 없습니다.";
                }
            }
        }

        // 단일 push_send_log 테이블에 기록
        try {
            pushSendLogRepository.saveAndFlush(PushSendLogEntity.builder()
                    .batchId(batch.sendId)
                    .messageType(PushSendLogEntity.TYPE_NOTICE)
                    .memberId(memberSnapshot.memberId())
                    .installationId(logInstallationId)
                    .platform(deviceSnapshot.platform().name())
                    .title(title)
                    .body(body)
                    .status(status)
                    .errorCode(errorCode)
                    .errorMessage(errorMessage)
                    .sentAt(nowSeoul())
                    .build());
        } catch (RuntimeException logFailure) {
            log.warn("Failed to persist push_send_log batchId={}: {}", batch.sendId, logFailure.getMessage());
        }

        switch (status) {
            case PushSendLogEntity.STATUS_ACCEPTED -> batch.acceptedCount.incrementAndGet();
            case PushSendLogEntity.STATUS_SKIPPED -> batch.skippedCount.incrementAndGet();
            case PushSendLogEntity.STATUS_UNKNOWN -> batch.unknownCount.incrementAndGet();
            default -> batch.failedCount.incrementAndGet();
        }
        batch.addDeviceResult(
                memberSnapshot.memberId(),
                new DeviceDeliveryResult(
                        deviceSnapshot.installationId(),
                        deviceSnapshot.platform(),
                        status,
                        errorCode,
                        errorMessage));
    }

    @PreDestroy
    public void shutdown() {
        sendExecutor.shutdownNow();
    }

    private void pruneOldEntries() {
        LocalDateTime now = nowSeoul();
        recipientSets.entrySet().removeIf(e -> !e.getValue().expiresAt.isAfter(now));
        if (recipientSets.size() > MAX_CACHED_SETS) {
            recipientSets.clear();
        }
        if (sendBatches.size() > MAX_CACHED_BATCHES) {
            sendBatches.clear();
            sendIdByAdminRequest.clear();
        }
    }

    private static String summarizeMemberStatus(List<DeviceDeliveryResult> devices) {
        if (devices.isEmpty()) {
            return "NO_DEVICE";
        }
        int accepted = 0;
        int skipped = 0;
        int unknown = 0;
        for (DeviceDeliveryResult d : devices) {
            switch (d.status()) {
                case "ACCEPTED" -> accepted++;
                case "SKIPPED" -> skipped++;
                case "UNKNOWN" -> unknown++;
                default -> { }
            }
        }
        int total = devices.size();
        if (accepted == total) {
            return "ACCEPTED";
        }
        if (accepted > 0) {
            return "PARTIAL";
        }
        if (skipped == total) {
            return "SKIPPED";
        }
        if (unknown == total) {
            return "UNKNOWN";
        }
        return "FAILED";
    }

    private static MemberSearchFilter resolveMemberFilter(
            String keyword, String deviceRegistrationRaw, String platformRaw) {
        String trimmedKeyword = keyword == null ? "" : keyword.trim();
        boolean hasKeyword = !trimmedKeyword.isEmpty();
        String pattern = hasKeyword ? "%" + trimmedKeyword.toLowerCase(Locale.ROOT) + "%" : "";

        String deviceRegistration = (deviceRegistrationRaw == null || deviceRegistrationRaw.isBlank())
                ? "ALL"
                : deviceRegistrationRaw.trim().toUpperCase(Locale.ROOT);
        if (!VALID_DEVICE_REGISTRATIONS.contains(deviceRegistration)) {
            throw WookAdminApiException.badRequest(
                    "INVALID_DEVICE_REGISTRATION",
                    "deviceRegistration은 ALL, REGISTERED, UNREGISTERED 중 하나여야 합니다.");
        }

        String platform = (platformRaw == null || platformRaw.isBlank())
                ? "ALL"
                : platformRaw.trim().toUpperCase(Locale.ROOT);
        if (!VALID_PLATFORMS.contains(platform)) {
            throw WookAdminApiException.badRequest(
                    "INVALID_PLATFORM",
                    "platform은 ALL, ANDROID, WEB 중 하나여야 합니다.");
        }

        if ("UNREGISTERED".equals(deviceRegistration) && !"ALL".equals(platform)) {
            throw WookAdminApiException.badRequest(
                    "CONFLICTING_MEMBER_FILTER",
                    "등록 기기가 없는 회원(UNREGISTERED) 필터와 특정 플랫폼(ANDROID/WEB) 필터는 함께 사용할 수 없습니다.");
        }

        boolean filterByPlatform = !"ALL".equals(platform);
        Platform platformEnum = filterByPlatform ? Platform.valueOf(platform) : Platform.ANDROID;
        return new MemberSearchFilter(
                trimmedKeyword, hasKeyword, pattern, deviceRegistration, filterByPlatform, platformEnum);
    }

    private static void validatePagination(int page, int size) {
        if (page < 0) {
            throw WookAdminApiException.badRequest("INVALID_PAGE", "page는 0 이상이어야 합니다.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw WookAdminApiException.badRequest(
                    "INVALID_PAGE_SIZE", "size는 1 이상 " + MAX_PAGE_SIZE + " 이하여야 합니다.");
        }
    }

    private static String parseUuid(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw WookAdminApiException.badRequest(
                    "INVALID_" + field.toUpperCase(Locale.ROOT), field + "가 필요합니다.");
        }
        try {
            return UUID.fromString(raw.trim()).toString();
        } catch (IllegalArgumentException e) {
            throw WookAdminApiException.badRequest(
                    "INVALID_" + field.toUpperCase(Locale.ROOT), field + "는 UUID 형식이어야 합니다.");
        }
    }

    private static String validateText(String raw, String label, int maxLen) {
        if (raw == null || raw.isBlank()) {
            throw WookAdminApiException.badRequest("INVALID_TEXT", label + "을(를) 입력해 주세요.");
        }
        String trimmed = raw.trim();
        if (trimmed.length() > maxLen) {
            throw WookAdminApiException.badRequest("INVALID_TEXT", label + "은(는) 1~" + maxLen + "자여야 합니다.");
        }
        return trimmed;
    }

    private static String sha256(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private LocalDateTime nowSeoul() {
        return ZonedDateTime.now(clock).withZoneSameInstant(WookAdminConfig.SEOUL).toLocalDateTime();
    }

    private static OffsetDateTime toSeoulOffset(LocalDateTime localDateTime) {
        return localDateTime.atZone(WookAdminConfig.SEOUL).toOffsetDateTime();
    }

    private record MemberSearchFilter(
            String trimmedKeyword,
            boolean hasKeyword,
            String pattern,
            String deviceRegistration,
            boolean filterByPlatform,
            Platform platformEnum) {
    }

    private record InMemoryRecipientSet(
            String recipientSetId,
            Long adminId,
            List<FrozenMemberSnapshot> members,
            int targetDeviceCount,
            int noDeviceMemberCount,
            LocalDateTime expiresAt) {
    }

    private static final class InMemorySendBatch {
        final String sendId;
        final Long adminId;
        final String requestHash;
        final List<FrozenMemberSnapshot> members;
        final int targetDeviceCount;
        final int noDeviceMemberCount;

        volatile String state = "PROCESSING";
        final AtomicInteger acceptedCount = new AtomicInteger(0);
        final AtomicInteger failedCount = new AtomicInteger(0);
        final AtomicInteger skippedCount = new AtomicInteger(0);
        final AtomicInteger unknownCount = new AtomicInteger(0);
        final ConcurrentHashMap<Long, List<DeviceDeliveryResult>> resultsByMemberId = new ConcurrentHashMap<>();

        InMemorySendBatch(
                String sendId,
                Long adminId,
                String requestHash,
                List<FrozenMemberSnapshot> members,
                int targetDeviceCount,
                int noDeviceMemberCount) {
            this.sendId = sendId;
            this.adminId = adminId;
            this.requestHash = requestHash;
            this.members = members;
            this.targetDeviceCount = targetDeviceCount;
            this.noDeviceMemberCount = noDeviceMemberCount;
        }

        void addDeviceResult(Long memberId, DeviceDeliveryResult result) {
            resultsByMemberId.compute(memberId, (k, existing) -> {
                List<DeviceDeliveryResult> next = existing == null ? new ArrayList<>() : new ArrayList<>(existing);
                next.add(result);
                return next;
            });
        }
    }
}
