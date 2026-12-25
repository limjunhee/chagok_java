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

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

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
import com.example.chagok.admin.model.entity.WookNoticeDeliveryEntity;
import com.example.chagok.admin.model.entity.WookNoticeRecipientSetEntity;
import com.example.chagok.admin.model.entity.WookNoticeSendJobEntity;
import com.example.chagok.admin.repository.WookBulkNoticeRepository;
import com.example.chagok.admin.repository.WookNoticeDeliveryRepository;
import com.example.chagok.admin.repository.WookNoticeRecipientSetRepository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;
import com.example.chagok.notification.service.MemberPushInstallationService;

import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class WookBulkNoticeService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_TITLE_LENGTH = 100;
    private static final int MAX_BODY_LENGTH = 500;
    private static final Duration RECIPIENT_SET_TTL = Duration.ofMinutes(30);
    private static final Set<String> VALID_DEVICE_REGISTRATIONS = Set.of("ALL", "REGISTERED", "UNREGISTERED");
    private static final Set<String> VALID_PLATFORMS = Set.of("ALL", "ANDROID", "WEB");

    private final AccessChecker accessChecker;
    private final WookBulkNoticeRepository noticeRepository;
    private final WookNoticeRecipientSetRepository recipientSetRepository;
    private final WookNoticeDeliveryRepository deliveryRepository;
    private final MemberPushInstallationService memberPushInstallationService;
    private final WookBulkNoticeDispatchService dispatchService;
    private final JsonMapper jsonMapper;
    private final Clock clock;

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

    @Transactional
    public RecipientSetResponse createRecipientSet(LoginUser loginUser, CreateRecipientSetRequest request) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        if (request == null || request.selectionMode() == null || request.selectionMode().isBlank()) {
            throw WookAdminApiException.badRequest("INVALID_SELECTION_MODE", "selectionMode는 EXPLICIT 또는 ALL_FILTERED여야 합니다.");
        }

        String mode = request.selectionMode().trim().toUpperCase(Locale.ROOT);
        MemberSearchFilter filter = resolveMemberFilter(
                request.keyword(), request.deviceRegistration(), request.platform());
        String trimmedKeyword = filter.trimmedKeyword();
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

        WookNoticeRecipientSetEntity entity = WookNoticeRecipientSetEntity.builder()
                .recipientSetId(recipientSetId)
                .adminId(admin.getAdminId())
                .selectionMode(mode)
                .filterKeyword(trimmedKeyword.isEmpty() ? null : truncate(trimmedKeyword, 100))
                .selectedMemberCount(snapshots.size())
                .targetDeviceCount(targetDeviceCount)
                .noDeviceMemberCount(noDeviceMemberCount)
                .snapshotJson(writeJson(snapshots))
                .expiresAt(expiresAt)
                .createdAt(now)
                .build();
        recipientSetRepository.saveAndFlush(entity);

        return new RecipientSetResponse(
                recipientSetId,
                snapshots.size(),
                targetDeviceCount,
                noDeviceMemberCount,
                toSeoulOffset(expiresAt));
    }

    @Transactional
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

        // 1) Idempotency check before side effects
        WookNoticeSendJobEntity existing = noticeRepository
                .findByAdminIdAndRequestId(admin.getAdminId(), requestId)
                .orElse(null);
        if (existing != null) {
            if (!existing.getRequestHash().equals(requestHash)) {
                throw WookAdminApiException.conflict(
                        "REQUEST_ID_CONFLICT", "같은 requestId로 서로 다른 공지 발송 요청을 보낼 수 없습니다.");
            }
            return new SendAcceptedResponse(existing.getSendId(), existing.getState());
        }

        // 2) Verify recipientSet ownership & TTL
        WookNoticeRecipientSetEntity recipientSet = recipientSetRepository.findById(recipientSetId)
                .orElseThrow(() -> WookAdminApiException.notFound(
                        "RECIPIENT_SET_NOT_FOUND", "발송 대상 집합을 찾을 수 없습니다."));
        if (!recipientSet.getAdminId().equals(admin.getAdminId())) {
            throw WookAdminApiException.forbidden(
                    "FORBIDDEN", "다른 관리자가 생성한 발송 대상 집합은 사용할 수 없습니다.");
        }
        LocalDateTime now = nowSeoul();
        if (!recipientSet.getExpiresAt().isAfter(now)) {
            throw WookAdminApiException.conflict(
                    "RECIPIENT_SET_EXPIRED", "발송 대상 집합의 유효기간이 만료되었습니다. 대상을 다시 확정해 주세요.");
        }

        // 3) Check Firebase availability BEFORE accepting job
        if (!memberPushInstallationService.isPushEnabled()) {
            throw new WookAdminApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "FIREBASE_DISABLED",
                    "Firebase 발송이 비활성화되어 있습니다. 서버 설정을 확인해 주세요.");
        }

        List<FrozenMemberSnapshot> snapshots = readSnapshots(recipientSet.getSnapshotJson());
        String sendId = UUID.randomUUID().toString();
        boolean hasDevices = recipientSet.getTargetDeviceCount() > 0;
        String initialState = hasDevices ? "QUEUED" : "COMPLETED";

        WookNoticeSendJobEntity job = WookNoticeSendJobEntity.builder()
                .sendId(sendId)
                .adminId(admin.getAdminId())
                .requestId(requestId)
                .requestHash(requestHash)
                .recipientSetId(recipientSetId)
                .title(title)
                .body(body)
                .state(initialState)
                .selectedMemberCount(recipientSet.getSelectedMemberCount())
                .targetDeviceCount(recipientSet.getTargetDeviceCount())
                .acceptedDeviceCount(0)
                .failedDeviceCount(0)
                .skippedDeviceCount(0)
                .unknownDeviceCount(0)
                .noDeviceMemberCount(recipientSet.getNoDeviceMemberCount())
                .createdAt(now)
                .updatedAt(now)
                .completedAt(hasDevices ? null : now)
                .build();

        try {
            noticeRepository.saveAndFlush(job);
        } catch (DataIntegrityViolationException duplicate) {
            WookNoticeSendJobEntity raced = noticeRepository
                    .findByAdminIdAndRequestId(admin.getAdminId(), requestId)
                    .orElseThrow(() -> WookAdminApiException.conflict("REQUEST_ID_CONFLICT", "중복 요청 충돌이 발생했습니다."));
            if (!raced.getRequestHash().equals(requestHash)) {
                throw WookAdminApiException.conflict(
                        "REQUEST_ID_CONFLICT", "같은 requestId로 서로 다른 공지 발송 요청을 보낼 수 없습니다.");
            }
            return new SendAcceptedResponse(raced.getSendId(), raced.getState());
        }

        if (hasDevices) {
            List<WookNoticeDeliveryEntity> deliveries = new ArrayList<>(recipientSet.getTargetDeviceCount());
            for (FrozenMemberSnapshot member : snapshots) {
                for (FrozenDeviceSnapshot device : member.devices()) {
                    deliveries.add(WookNoticeDeliveryEntity.builder()
                            .sendId(sendId)
                            .memberId(member.memberId())
                            .memberName(member.name())
                            .memberLoginId(member.loginId())
                            .installationId(device.installationId())
                            .platform(device.platform())
                            .status("PENDING")
                            .updatedAt(now)
                            .build());
                }
            }
            deliveryRepository.saveAllAndFlush(deliveries);

            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        dispatchService.enqueue(sendId);
                    }
                });
            } else {
                dispatchService.enqueue(sendId);
            }
        }

        return new SendAcceptedResponse(sendId, initialState);
    }

    @Transactional(readOnly = true)
    public SendStatusResponse getSendStatus(LoginUser loginUser, String sendId, int page, int size) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        validatePagination(page, size);

        WookNoticeSendJobEntity job = noticeRepository.findById(sendId)
                .orElseThrow(() -> WookAdminApiException.notFound("SEND_JOB_NOT_FOUND", "공지 발송 작업을 찾을 수 없습니다."));
        if (!job.getAdminId().equals(admin.getAdminId())) {
            throw WookAdminApiException.forbidden("FORBIDDEN", "다른 관리자의 공지 발송 결과는 조회할 수 없습니다.");
        }

        WookNoticeRecipientSetEntity recipientSet = recipientSetRepository.findById(job.getRecipientSetId())
                .orElseThrow(() -> WookAdminApiException.notFound("RECIPIENT_SET_NOT_FOUND", "발송 대상 정보를 찾을 수 없습니다."));
        List<FrozenMemberSnapshot> allMembers = readSnapshots(recipientSet.getSnapshotJson());
        int totalElements = allMembers.size();
        int fromIdx = Math.min(page * size, totalElements);
        int toIdx = Math.min(fromIdx + size, totalElements);
        List<FrozenMemberSnapshot> pageMembers = allMembers.subList(fromIdx, toIdx);

        Map<Long, List<DeviceDeliveryResult>> devicesByMemberId = new HashMap<>();
        if (!pageMembers.isEmpty()) {
            List<Long> pageMemberIds = pageMembers.stream().map(FrozenMemberSnapshot::memberId).toList();
            List<WookNoticeDeliveryEntity> deliveries =
                    deliveryRepository.findAllBySendIdAndMemberIdInOrderByDeliveryIdAsc(sendId, pageMemberIds);
            for (WookNoticeDeliveryEntity d : deliveries) {
                devicesByMemberId.computeIfAbsent(d.getMemberId(), k -> new ArrayList<>())
                        .add(new DeviceDeliveryResult(
                                d.getInstallationId(),
                                d.getPlatform(),
                                d.getStatus(),
                                d.getErrorCode(),
                                d.getErrorMessage()));
            }
        }

        List<MemberDeliveryResult> memberResults = new ArrayList<>(pageMembers.size());
        for (FrozenMemberSnapshot member : pageMembers) {
            List<DeviceDeliveryResult> devices =
                    List.copyOf(devicesByMemberId.getOrDefault(member.memberId(), List.of()));
            String summary = summarizeMemberStatus(devices);
            memberResults.add(new MemberDeliveryResult(
                    member.memberId(), member.name(), member.loginId(), summary, devices));
        }

        return new SendStatusResponse(
                job.getSendId(),
                job.getState(),
                job.getSelectedMemberCount(),
                job.getTargetDeviceCount(),
                job.getAcceptedDeviceCount(),
                job.getFailedDeviceCount(),
                job.getSkippedDeviceCount(),
                job.getUnknownDeviceCount(),
                job.getNoDeviceMemberCount(),
                memberResults,
                page,
                size,
                totalElements);
    }

    private static String summarizeMemberStatus(List<DeviceDeliveryResult> devices) {
        if (devices.isEmpty()) {
            return "NO_DEVICE";
        }
        int accepted = 0;
        int failed = 0;
        int skipped = 0;
        int unknown = 0;
        int inProgress = 0;
        for (DeviceDeliveryResult d : devices) {
            switch (d.status()) {
                case "ACCEPTED" -> accepted++;
                case "FAILED" -> failed++;
                case "SKIPPED" -> skipped++;
                case "UNKNOWN" -> unknown++;
                default -> inProgress++;
            }
        }
        if (inProgress > 0) {
            return "PROCESSING";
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

    private record MemberSearchFilter(
            String trimmedKeyword,
            boolean hasKeyword,
            String pattern,
            String deviceRegistration,
            boolean filterByPlatform,
            Platform platformEnum) {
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
            throw WookAdminApiException.badRequest("INVALID_" + field.toUpperCase(Locale.ROOT), field + "가 필요합니다.");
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

    private static String truncate(String value, int maxLen) {
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private String writeJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new IllegalStateException("JSON 직렬화에 실패했습니다.", e);
        }
    }

    private List<FrozenMemberSnapshot> readSnapshots(String json) {
        try {
            return jsonMapper.readValue(json, new TypeReference<List<FrozenMemberSnapshot>>() {});
        } catch (JacksonException e) {
            throw new IllegalStateException("수신자 스냅샷 역직렬화에 실패했습니다.", e);
        }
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
}
