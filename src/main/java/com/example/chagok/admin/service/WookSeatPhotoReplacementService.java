package com.example.chagok.admin.service;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.admin.config.WookAdminConfig;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.DetectedSeatItem;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.DiffEntry;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ImageSize;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.LayoutDiff;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.LayoutSeatItem;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.OpenRecordSummary;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.PhotoAnalysisResponse;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ReplaceLayoutRequest;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ReplaceLayoutResponse;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.SeatConflict;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.SeatMappingInput;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ZoneLayoutResponse;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookParkingAuditEntity;
import com.example.chagok.admin.model.entity.WookParkingIdempotencyEntity;
import com.example.chagok.admin.model.entity.WookSeatPhotoAnalysisEntity;
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.WookParkingAuditRepository;
import com.example.chagok.admin.repository.WookParkingIdempotencyRepository;
import com.example.chagok.admin.repository.WookParkingManagementRepository;
import com.example.chagok.admin.repository.WookSeatPhotoAnalysisRepository;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.admin.service.WookSeatPhotoAnalysisClient.PythonPhotoAnalysisResult;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.vehicle.model.entity.VehicleEntity;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
public class WookSeatPhotoReplacementService {

    private static final String SCOPE_REPLACE_LAYOUT = "REPLACE_LAYOUT";
    private static final Duration ANALYSIS_TTL = Duration.ofMinutes(30);
    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "image/jpeg", "image/jpg", "image/png", "image/webp");
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(".jpg", ".jpeg", ".png", ".webp");
    private static final Pattern DIGITS_ONLY = Pattern.compile("[0-9]+");

    private final AccessChecker accessChecker;
    private final ZoneRepository zoneRepository;
    private final SeatRepository seatRepository;
    private final WookZoneLayoutV2Repository zoneLayoutRepository;
    private final WookSeatPhotoAnalysisRepository analysisRepository;
    private final WookParkingManagementRepository managementRepository;
    private final WookParkingIdempotencyRepository idempotencyRepository;
    private final WookParkingAuditRepository auditRepository;
    private final WookSeatPhotoAnalysisClient analysisClient;
    private final NotificationService notificationService;
    private final TransactionTemplate transactionTemplate;
    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final long maxImageBytes;

    public WookSeatPhotoReplacementService(
            AccessChecker accessChecker,
            ZoneRepository zoneRepository,
            SeatRepository seatRepository,
            WookZoneLayoutV2Repository zoneLayoutRepository,
            WookSeatPhotoAnalysisRepository analysisRepository,
            WookParkingManagementRepository managementRepository,
            WookParkingIdempotencyRepository idempotencyRepository,
            WookParkingAuditRepository auditRepository,
            WookSeatPhotoAnalysisClient analysisClient,
            NotificationService notificationService,
            TransactionTemplate transactionTemplate,
            JsonMapper jsonMapper,
            Clock clock,
            @Value("${app.wook-seat-photo.max-bytes:20971520}") long maxImageBytes) {
        this.accessChecker = accessChecker;
        this.zoneRepository = zoneRepository;
        this.seatRepository = seatRepository;
        this.zoneLayoutRepository = zoneLayoutRepository;
        this.analysisRepository = analysisRepository;
        this.managementRepository = managementRepository;
        this.idempotencyRepository = idempotencyRepository;
        this.auditRepository = auditRepository;
        this.analysisClient = analysisClient;
        this.notificationService = notificationService;
        this.transactionTemplate = transactionTemplate;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
        this.maxImageBytes = maxImageBytes;
    }

    @Transactional(readOnly = true)
    public ZoneLayoutResponse getZoneLayout(LoginUser loginUser, Long zoneId) {
        ZoneEntity zone = requireAuthorizedZone(loginUser, zoneId);
        WookZoneLayoutV2Entity layout = zoneLayoutRepository.findById(zoneId).orElse(null);
        List<SeatEntity> seats = loadSortedActiveSeats(zoneId, zone.getZoneName());
        List<LayoutSeatItem> seatItems = buildLayoutSeatItems(seats, layout);

        return new ZoneLayoutResponse(
                zone.getZoneId(),
                zone.getFloor().getFloorId(),
                layout == null ? 0L : layout.getRevision(),
                layout == null ? null : layout.getReferenceWidth(),
                layout == null ? null : layout.getReferenceHeight(),
                seatItems);
    }

    /**
     * 사진 분석 요청: DB 행 잠금을 잡은 채 Python 추론을 기다리지 않도록
     * (1) 짧은 트랜잭션으로 analysisId 발급·최신 등록 → (2) 트랜잭션 밖 Python 호출 → (3) 짧은 트랜잭션으로 미리보기 저장
     */
    public PhotoAnalysisResponse analyzeZonePhoto(
            LoginUser loginUser,
            Long zoneId,
            MultipartFile file,
            String rawRequestId,
            Long expectedRevision) {
        if (expectedRevision == null || expectedRevision < 0) {
            throw WookAdminApiException.badRequest("INVALID_EXPECTED_REVISION", "expectedRevision은 0 이상이어야 합니다.");
        }
        String requestId = parseUuid(rawRequestId, "requestId");
        ValidatedFile validatedFile = validateUploadedImage(file);
        String requestHash = sha256(zoneId + "|" + expectedRevision + "|" + validatedFile.sha256());

        // 1단계: 짧은 트랜잭션에서 권한·중복·revision 확인 후 analysisId 발급 및 최신 분석으로 등록
        AnalysisRegistration reg = transactionTemplate.execute(status -> {
            AdminEntity admin = accessChecker.findAdmin(loginUser);
            ZoneEntity zone = requireAuthorizedZone(loginUser, zoneId);

            WookSeatPhotoAnalysisEntity existing = analysisRepository
                    .findByAdminIdAndRequestId(admin.getAdminId(), requestId)
                    .orElse(null);
            if (existing != null) {
                if (!existing.getRequestHash().equals(requestHash)) {
                    throw WookAdminApiException.conflict(
                            "REQUEST_ID_CONFLICT", "같은 requestId로 서로 다른 사진 분석 요청을 보낼 수 없습니다.");
                }
                if ("READY".equals(existing.getStatus()) && existing.getResponseJson() != null) {
                    return AnalysisRegistration.replayed(
                            readJson(existing.getResponseJson(), PhotoAnalysisResponse.class));
                }
                throw WookAdminApiException.conflict(
                        "ANALYSIS_IN_PROGRESS_OR_FAILED", "이전 동일 requestId 분석이 완료되지 않았습니다.");
            }

            long currentRevision = zoneLayoutRepository.findById(zoneId)
                    .map(WookZoneLayoutV2Entity::getRevision)
                    .orElse(0L);
            if (currentRevision != expectedRevision) {
                throw WookAdminApiException.conflict(
                        "LAYOUT_REVISION_CONFLICT",
                        "구역 배치가 이미 변경되었습니다. 최신 배치를 다시 불러온 뒤 시도해 주세요.",
                        Map.of("currentRevision", currentRevision, "expectedRevision", expectedRevision));
            }

            LocalDateTime now = nowSeoul();
            String analysisId = UUID.randomUUID().toString();
            analysisRepository.clearLatestForZone(zoneId, now);
            analysisRepository.saveAndFlush(WookSeatPhotoAnalysisEntity.builder()
                    .analysisId(analysisId)
                    .zoneId(zoneId)
                    .branchId(zone.getFloor().getBranch().getBranchId())
                    .adminId(admin.getAdminId())
                    .requestId(requestId)
                    .requestHash(requestHash)
                    .baseRevision(currentRevision)
                    .latest(true)
                    .status("PENDING")
                    .expiresAt(now.plus(ANALYSIS_TTL))
                    .createdAt(now)
                    .updatedAt(now)
                    .build());

            return AnalysisRegistration.created(analysisId, zone.getZoneName(), currentRevision);
        });

        if (reg.replayedResponse() != null) {
            return reg.replayedResponse();
        }

        // 2단계: DB 트랜잭션 밖에서 Python 분석 서버 호출
        PythonPhotoAnalysisResult pyResult;
        try {
            pyResult = analysisClient.analyze(
                    validatedFile.bytes(),
                    validatedFile.filename(),
                    validatedFile.contentType(),
                    reg.analysisId(),
                    zoneId,
                    reg.zoneName());
        } catch (RuntimeException failure) {
            transactionTemplate.executeWithoutResult(status ->
                    analysisRepository.findById(reg.analysisId()).ifPresent(entity -> {
                        entity.setStatus("FAILED");
                        entity.setUpdatedAt(nowSeoul());
                        analysisRepository.saveAndFlush(entity);
                    }));
            throw failure;
        }

        // 3단계: 짧은 트랜잭션에서 최신 analysisId·revision 재확인, diff/충돌 미리보기 계산 및 보관
        return transactionTemplate.execute(status -> {
            WookSeatPhotoAnalysisEntity entity = analysisRepository.findById(reg.analysisId())
                    .orElseThrow(() -> WookAdminApiException.notFound("ANALYSIS_NOT_FOUND", "분석 정보를 찾을 수 없습니다."));
            long latestRevision = zoneLayoutRepository.findById(zoneId)
                    .map(WookZoneLayoutV2Entity::getRevision)
                    .orElse(0L);
            boolean stillLatest = entity.isLatest() && latestRevision == entity.getBaseRevision();

            List<SeatEntity> currentSeats = loadSortedActiveSeats(zoneId, reg.zoneName());
            PreviewComputation preview = computePreview(reg.zoneName(), currentSeats, pyResult.seats());

            PhotoAnalysisResponse response = new PhotoAnalysisResponse(
                    entity.getAnalysisId(),
                    zoneId,
                    entity.getBaseRevision(),
                    stillLatest,
                    toSeoulOffset(entity.getExpiresAt()),
                    pyResult.imageSize(),
                    pyResult.seats(),
                    preview.diff(),
                    preview.conflicts(),
                    preview.mappingRequiresReview());

            entity.setStatus("READY");
            entity.setImageWidth(pyResult.imageSize().width());
            entity.setImageHeight(pyResult.imageSize().height());
            entity.setResultJson(writeJson(new StoredAnalysisPayload(
                    pyResult.imageSize(), pyResult.seats(), preview.mappingRequiresReview())));
            entity.setResponseJson(writeJson(response));
            entity.setUpdatedAt(nowSeoul());
            analysisRepository.saveAndFlush(entity);

            return response;
        });
    }

    @Transactional
    public ReplaceLayoutResponse replaceZoneLayout(
            LoginUser loginUser, Long zoneId, ReplaceLayoutRequest request) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        if (request == null) {
            throw WookAdminApiException.badRequest("INVALID_REQUEST", "배치 교체 요청 본문이 필요합니다.");
        }
        String requestId = parseUuid(request.requestId(), "requestId");
        String analysisId = parseUuid(request.analysisId(), "analysisId");
        if (request.expectedRevision() == null || request.expectedRevision() < 0) {
            throw WookAdminApiException.badRequest("INVALID_EXPECTED_REVISION", "expectedRevision은 0 이상이어야 합니다.");
        }
        if (request.mappings() == null) {
            throw WookAdminApiException.badRequest("INVALID_MAPPINGS", "mappings 목록이 필요합니다.");
        }

        ZoneEntity zone = managementRepository.findZoneByIdForUpdate(zoneId)
                .orElseThrow(() -> WookAdminApiException.notFound("ZONE_NOT_FOUND", "구역을 찾을 수 없습니다."));
        Long branchId = zone.getFloor().getBranch().getBranchId();
        accessChecker.checkAdminBranch(loginUser, branchId);

        String requestHash = sha256(zoneId + "|" + analysisId + "|" + request.expectedRevision()
                + "|" + writeJson(request.mappings()));
        WookParkingIdempotencyEntity existingIdem = idempotencyRepository
                .findByAdminIdAndScopeAndRequestId(admin.getAdminId(), SCOPE_REPLACE_LAYOUT, requestId)
                .orElse(null);
        if (existingIdem != null) {
            if (!existingIdem.getRequestHash().equals(requestHash)) {
                throw WookAdminApiException.conflict(
                        "REQUEST_ID_CONFLICT", "같은 requestId로 서로 다른 배치 교체 요청을 보낼 수 없습니다.");
            }
            return readJson(existingIdem.getResponseJson(), ReplaceLayoutResponse.class);
        }

        WookSeatPhotoAnalysisEntity analysis = analysisRepository.findById(analysisId)
                .orElseThrow(() -> WookAdminApiException.notFound("ANALYSIS_NOT_FOUND", "분석 결과를 찾을 수 없습니다."));
        if (!analysis.getAdminId().equals(admin.getAdminId())
                || !analysis.getBranchId().equals(branchId)) {
            throw WookAdminApiException.forbidden("FORBIDDEN", "본인이 요청한 담당 지점의 분석 결과만 적용할 수 있습니다.");
        }
        if (!analysis.getZoneId().equals(zoneId)) {
            throw WookAdminApiException.badRequest("ANALYSIS_ZONE_MISMATCH", "분석 결과의 구역과 요청 구역이 다릅니다.");
        }
        if (!"READY".equals(analysis.getStatus()) || analysis.getResultJson() == null) {
            throw WookAdminApiException.conflict("ANALYSIS_NOT_READY", "적용 가능한 분석 결과가 아닙니다.");
        }
        LocalDateTime now = nowSeoul();
        if (!analysis.getExpiresAt().isAfter(now)) {
            throw WookAdminApiException.conflict("ANALYSIS_EXPIRED", "분석 결과의 유효기간이 만료되었습니다. 다시 분석해 주세요.");
        }
        if (!analysis.isLatest()) {
            throw WookAdminApiException.conflict("STALE_ANALYSIS", "최신 사진 분석 결과가 아니므로 적용할 수 없습니다.");
        }

        WookZoneLayoutV2Entity currentLayout = zoneLayoutRepository.findById(zoneId).orElse(null);
        long currentRevision = currentLayout == null ? 0L : currentLayout.getRevision();
        if (currentRevision != request.expectedRevision() || currentRevision != analysis.getBaseRevision()) {
            throw WookAdminApiException.conflict(
                    "LAYOUT_REVISION_CONFLICT",
                    "구역 배치가 변경되어 교체할 수 없습니다. 최신 배치로 다시 분석해 주세요.",
                    Map.of("currentRevision", currentRevision,
                            "expectedRevision", request.expectedRevision(),
                            "analysisBaseRevision", analysis.getBaseRevision()));
        }

        StoredAnalysisPayload payload = readJson(analysis.getResultJson(), StoredAnalysisPayload.class);
        Map<String, DetectedSeatItem> detectedById = new LinkedHashMap<>();
        for (DetectedSeatItem d : payload.seats()) {
            detectedById.put(d.detectedId(), d);
        }

        // 현재 구역의 비제외 주차면을 seat_id 오름차순으로 비관적 잠금
        List<SeatEntity> currentSeats = managementRepository.findActiveSeatsByZoneForUpdate(zoneId);
        Map<Long, SeatEntity> currentById = new LinkedHashMap<>();
        for (SeatEntity s : currentSeats) {
            currentById.put(s.getSeatId(), s);
        }

        // mappings 검증: 모든 detectedId 커버, 중복 금지, 실제 해당 구역 면만 허용
        Map<String, Long> mappingByDetectedId = new LinkedHashMap<>();
        Set<Long> mappedExistingIds = new HashSet<>();
        for (SeatMappingInput input : request.mappings()) {
            if (input == null || input.detectedId() == null || input.detectedId().isBlank()) {
                throw WookAdminApiException.badRequest("INVALID_MAPPINGS", "mappings에 유효하지 않은 detectedId가 있습니다.");
            }
            String did = input.detectedId().trim();
            if (!detectedById.containsKey(did)) {
                throw WookAdminApiException.badRequest("INVALID_MAPPINGS", "분석 결과에 없는 detectedId입니다: " + did);
            }
            if (mappingByDetectedId.containsKey(did)) {
                throw WookAdminApiException.badRequest("DUPLICATE_MAPPING", "중복된 detectedId 매핑입니다: " + did);
            }
            Long existingId = input.existingSeatId();
            if (existingId != null) {
                if (!currentById.containsKey(existingId)) {
                    throw WookAdminApiException.badRequest(
                            "INVALID_EXISTING_SEAT", "해당 구역의 현재 주차면이 아닙니다: " + existingId);
                }
                if (!mappedExistingIds.add(existingId)) {
                    throw WookAdminApiException.badRequest(
                            "DUPLICATE_EXISTING_SEAT_MAPPING", "하나의 기존 주차면에 중복 매핑할 수 없습니다: " + existingId);
                }
            }
            mappingByDetectedId.put(did, existingId);
        }
        if (mappingByDetectedId.size() != detectedById.size()) {
            throw WookAdminApiException.badRequest(
                    "INCOMPLETE_MAPPINGS", "모든 검출 주차면에 대한 mappings를 지정해야 합니다.");
        }

        // 제외 대상 면 식별 및 충돌 검사 (OCCUPIED, 미출차 기록, 차량의 현재 seat_id 연결 차단)
        List<SeatEntity> toRetire = new ArrayList<>();
        for (SeatEntity existing : currentSeats) {
            if (!mappedExistingIds.contains(existing.getSeatId())) {
                toRetire.add(existing);
            }
        }
        List<SeatConflict> conflicts = collectSeatConflicts(toRetire);
        if (!conflicts.isEmpty()) {
            throw WookAdminApiException.conflict(
                    "LAYOUT_REPLACEMENT_CONFLICT",
                    "점유 중이거나 차량·미출차 기록이 연결된 주차면은 제외할 수 없습니다.",
                    Map.of("conflicts", conflicts));
        }

        // 1) 제외 면을 물리 삭제하지 않고 retiredAt으로만 표시해 과거 FK/이력을 보존한다. (수동 active 값도 보존)
        for (SeatEntity retireSeat : toRetire) {
            retireSeat.retire(now);
        }
        if (!toRetire.isEmpty()) {
            seatRepository.saveAllAndFlush(toRetire);
        }

        // 2) 유지 면 번호 변경 시 일시적 유니크 충돌을 피하기 위해 2단계 갱신
        List<SeatEntity> retainedToRename = new ArrayList<>();
        Map<Long, String> targetSeatNos = new HashMap<>();
        int retainedCount = 0;
        for (Map.Entry<String, Long> entry : mappingByDetectedId.entrySet()) {
            Long existingSeatId = entry.getValue();
            if (existingSeatId != null) {
                retainedCount++;
                SeatEntity existing = currentById.get(existingSeatId);
                String targetNo = detectedById.get(entry.getKey()).seatNo();
                if (!existing.getSeatNo().equals(targetNo)) {
                    retainedToRename.add(existing);
                    targetSeatNos.put(existingSeatId, targetNo);
                }
            }
        }
        if (!retainedToRename.isEmpty()) {
            for (int i = 0; i < retainedToRename.size(); i++) {
                SeatEntity s = retainedToRename.get(i);
                s.changeDetails("~R" + i + "_" + (s.getSeatId() % 10000), s.getSeatType());
            }
            seatRepository.saveAllAndFlush(retainedToRename);
            for (SeatEntity s : retainedToRename) {
                s.changeDetails(targetSeatNos.get(s.getSeatId()), s.getSeatType());
            }
            seatRepository.saveAllAndFlush(retainedToRename);
        }

        // 3) 신규 면 생성 (NORMAL / active=true / occupancyStatus=EMPTY), 기존 유지 면의 점유·기록은 보존
        List<SeatEntity> addedSeats = new ArrayList<>();
        Map<String, SeatEntity> finalSeatByDetectedId = new LinkedHashMap<>();
        for (Map.Entry<String, Long> entry : mappingByDetectedId.entrySet()) {
            String did = entry.getKey();
            Long existingSeatId = entry.getValue();
            if (existingSeatId != null) {
                finalSeatByDetectedId.put(did, currentById.get(existingSeatId));
            } else {
                DetectedSeatItem detected = detectedById.get(did);
                SeatEntity created = new SeatEntity(zone, detected.seatNo(), SeatType.NORMAL);
                addedSeats.add(created);
                finalSeatByDetectedId.put(did, created);
            }
        }
        if (!addedSeats.isEmpty()) {
            seatRepository.saveAllAndFlush(addedSeats);
        }

        // 4) 단일 배치 원본(WookZoneLayoutV2Entity)에 정규화 좌표 [0, 1]과 revision+1을 저장
        long nextRevision = currentRevision + 1;
        int refW = payload.imageSize().width();
        int refH = payload.imageSize().height();
        List<PhotoLayoutSeat> normalizedLayoutSeats = new ArrayList<>(finalSeatByDetectedId.size());
        for (Map.Entry<String, SeatEntity> entry : finalSeatByDetectedId.entrySet()) {
            DetectedSeatItem detected = detectedById.get(entry.getKey());
            SeatEntity seat = entry.getValue();
            String canonical = WookPersistenceV2Service.canonicalSeatNo(seat.getSeatNo(), zone.getZoneName());
            List<List<Double>> normPoly = normalizePolygon(detected.polygon(), refW, refH);
            normalizedLayoutSeats.add(new PhotoLayoutSeat(seat.getSeatId(), seat.getSeatNo(), canonical, normPoly,
                    detected.confidence()));
        }
        normalizedLayoutSeats.sort(Comparator.comparing(PhotoLayoutSeat::canonicalNo, WookSeatPhotoReplacementService::compareCanonical)
                .thenComparing(PhotoLayoutSeat::seatId));

        String seatsJson = writeJson(normalizedLayoutSeats);
        WookZoneLayoutV2Entity layoutEntity = currentLayout != null
                ? currentLayout
                : WookZoneLayoutV2Entity.builder()
                        .zoneId(zoneId)
                        .referenceWidth(refW)
                        .referenceHeight(refH)
                        .seatsJson(seatsJson)
                        .revision(nextRevision)
                        .build();
        layoutEntity.setReferenceWidth(refW);
        layoutEntity.setReferenceHeight(refH);
        layoutEntity.setSeatsJson(seatsJson);
        layoutEntity.setRevision(nextRevision);
        zoneLayoutRepository.saveAndFlush(layoutEntity);

        // 5) 분석 상태를 APPLIED로 마킹하고 감사 이력 + 멱등 응답 저장
        analysis.setStatus("APPLIED");
        analysis.setLatest(false);
        analysis.setUpdatedAt(now);
        analysisRepository.saveAndFlush(analysis);

        auditRepository.saveAndFlush(WookParkingAuditEntity.builder()
                .eventType(WookParkingAuditEntity.EVENT_LAYOUT_REPLACED)
                .requestId(requestId)
                .branchId(branchId)
                .branchName(zone.getFloor().getBranch().getName())
                .floorId(zone.getFloor().getFloorId())
                .floorName(zone.getFloor().getFloorName())
                .zoneId(zone.getZoneId())
                .zoneName(zone.getZoneName())
                .adminId(admin.getAdminId())
                .adminName(admin.getName())
                .reason("사진 기반 구역 배치 교체 (revision=" + nextRevision + ")")
                .processedAt(now)
                .build());

        List<SeatEntity> finalSortedSeats = loadSortedActiveSeats(zoneId, zone.getZoneName());
        List<LayoutSeatItem> seatItems = buildLayoutSeatItems(finalSortedSeats, layoutEntity);
        ReplaceLayoutResponse response = new ReplaceLayoutResponse(
                zoneId,
                nextRevision,
                addedSeats.size(),
                retainedCount,
                toRetire.size(),
                seatItems);

        idempotencyRepository.saveAndFlush(WookParkingIdempotencyEntity.builder()
                .adminId(admin.getAdminId())
                .scope(SCOPE_REPLACE_LAYOUT)
                .requestId(requestId)
                .requestHash(requestHash)
                .responseJson(writeJson(response))
                .createdAt(now)
                .build());

        notificationService.signalBranchAdmins(branchId, NotificationService.PARKING_CHANGED);
        return response;
    }

    private PreviewComputation computePreview(
            String zoneName, List<SeatEntity> currentSeats, List<DetectedSeatItem> detectedSeats) {
        Map<String, SeatEntity> currentByCanonical = new HashMap<>();
        for (SeatEntity s : currentSeats) {
            currentByCanonical.put(WookPersistenceV2Service.canonicalSeatNo(s.getSeatNo(), zoneName), s);
        }

        List<DiffEntry> added = new ArrayList<>();
        List<DiffEntry> retained = new ArrayList<>();
        Set<Long> matchedSeatIds = new HashSet<>();

        for (DetectedSeatItem d : detectedSeats) {
            String canonical = WookPersistenceV2Service.canonicalSeatNo(d.seatNo(), zoneName);
            SeatEntity match = currentByCanonical.get(canonical);
            if (match != null && matchedSeatIds.add(match.getSeatId())) {
                retained.add(new DiffEntry(d.detectedId(), match.getSeatId(), d.seatNo()));
            } else {
                added.add(new DiffEntry(d.detectedId(), null, d.seatNo()));
            }
        }

        List<SeatEntity> removedSeats = new ArrayList<>();
        List<DiffEntry> removed = new ArrayList<>();
        for (SeatEntity existing : currentSeats) {
            if (!matchedSeatIds.contains(existing.getSeatId())) {
                removedSeats.add(existing);
                removed.add(new DiffEntry(null, existing.getSeatId(), existing.getSeatNo()));
            }
        }

        List<SeatConflict> conflicts = collectSeatConflicts(removedSeats);
        // 제외 면과 신규 면이 동시에 존재하면 번호 재부여 가능성이 있어 관리자 매핑 검토를 요구한다.
        boolean mappingRequiresReview = (!added.isEmpty() && !removed.isEmpty()) || !conflicts.isEmpty();
        return new PreviewComputation(new LayoutDiff(added, retained, removed), conflicts, mappingRequiresReview);
    }

    private List<SeatConflict> collectSeatConflicts(List<SeatEntity> targetSeats) {
        if (targetSeats.isEmpty()) {
            return List.of();
        }
        List<Long> seatIds = targetSeats.stream().map(SeatEntity::getSeatId).toList();
        List<ParkingRecordEntity> openRecords = managementRepository.findOpenRecordsBySeatIds(seatIds);
        List<VehicleEntity> linkedVehicles = managementRepository.findVehiclesPointingToSeats(seatIds);

        Map<Long, List<ParkingRecordEntity>> openBySeatId = new HashMap<>();
        if (openRecords != null) {
            for (ParkingRecordEntity r : openRecords) {
                openBySeatId.computeIfAbsent(r.getSeat().getSeatId(), k -> new ArrayList<>()).add(r);
            }
        }
        Map<Long, List<VehicleEntity>> vehiclesBySeatId = new HashMap<>();
        if (linkedVehicles != null) {
            for (VehicleEntity v : linkedVehicles) {
                vehiclesBySeatId.computeIfAbsent(v.getSeat().getSeatId(), k -> new ArrayList<>()).add(v);
            }
        }

        List<SeatConflict> conflicts = new ArrayList<>();
        for (SeatEntity seat : targetSeats) {
            List<ParkingRecordEntity> opens = openBySeatId.getOrDefault(seat.getSeatId(), List.of());
            List<VehicleEntity> vehicles = vehiclesBySeatId.getOrDefault(seat.getSeatId(), List.of());

            for (ParkingRecordEntity open : opens) {
                conflicts.add(new SeatConflict(
                        seat.getSeatId(),
                        open.getRecordId(),
                        open.getVehicle().getPlateNumber(),
                        "OPEN_PARKING_RECORD"));
            }
            if (opens.isEmpty() && seat.getOccupancyStatus() == OccupancyStatus.OCCUPIED) {
                conflicts.add(new SeatConflict(seat.getSeatId(), null, null, "SEAT_OCCUPIED"));
            }
            Set<Long> openVehicleIds = new HashSet<>();
            for (ParkingRecordEntity open : opens) {
                openVehicleIds.add(open.getVehicle().getVehicleId());
            }
            for (VehicleEntity v : vehicles) {
                if (!openVehicleIds.contains(v.getVehicleId())) {
                    conflicts.add(new SeatConflict(
                            seat.getSeatId(), null, v.getPlateNumber(), "VEHICLE_SEAT_LINKED"));
                }
            }
        }
        return conflicts;
    }

    private List<LayoutSeatItem> buildLayoutSeatItems(
            List<SeatEntity> seats, WookZoneLayoutV2Entity layout) {
        Map<Long, List<List<Double>>> pixelPolygons = readPixelPolygons(layout);
        Map<Long, Double> confidences = readLayoutConfidences(layout);
        Map<Long, OpenRecordSummary> openBySeatId = new HashMap<>();
        if (!seats.isEmpty()) {
            List<Long> seatIds = seats.stream().map(SeatEntity::getSeatId).toList();
            List<ParkingRecordEntity> openRecords = managementRepository.findOpenRecordsBySeatIds(seatIds);
            if (openRecords != null) {
                for (ParkingRecordEntity r : openRecords) {
                    openBySeatId.putIfAbsent(r.getSeat().getSeatId(), new OpenRecordSummary(
                            r.getRecordId(),
                            r.getVehicle().getPlateNumber(),
                            toSeoulOffset(r.getEntryTime())));
                }
            }
        }

        return seats.stream()
                .map(seat -> new LayoutSeatItem(
                        seat.getSeatId(),
                        seat.getSeatNo(),
                        seat.getSeatType(),
                        seat.isActive(),
                        seat.getOccupancyStatus(),
                        pixelPolygons.get(seat.getSeatId()),
                        openBySeatId.get(seat.getSeatId()),
                        confidences.get(seat.getSeatId())))
                .toList();
    }

    private Map<Long, Double> readLayoutConfidences(WookZoneLayoutV2Entity layout) {
        Map<Long, Double> result = new HashMap<>();
        if (layout == null || layout.getSeatsJson() == null || layout.getSeatsJson().isBlank()) return result;
        try {
            JsonNode seats = jsonMapper.readTree(layout.getSeatsJson());
            if (!seats.isArray()) return result;
            for (JsonNode seat : seats) {
                Double confidence = WookSeatPhotoAnalysisClient.confidenceValue(seat.path("confidence"));
                if (seat.path("seat_id").isIntegralNumber() && confidence != null) {
                    result.put(seat.path("seat_id").asLong(), confidence);
                }
            }
        } catch (JacksonException ignored) {
        }
        return result;
    }

    private Map<Long, List<List<Double>>> readPixelPolygons(WookZoneLayoutV2Entity layout) {
        Map<Long, List<List<Double>>> result = new HashMap<>();
        if (layout == null || layout.getSeatsJson() == null || layout.getSeatsJson().isBlank()) {
            return result;
        }
        try {
            int refW = layout.getReferenceWidth();
            int refH = layout.getReferenceHeight();
            JsonNode arr = jsonMapper.readTree(layout.getSeatsJson());
            if (!arr.isArray()) {
                return result;
            }
            for (JsonNode item : arr) {
                JsonNode idNode = item.path("seat_id");
                JsonNode polyNode = item.path("polygon");
                if (!idNode.isIntegralNumber() || !polyNode.isArray() || polyNode.size() < 3) {
                    continue;
                }
                List<List<Double>> pts = new ArrayList<>(polyNode.size());
                for (JsonNode pt : polyNode) {
                    if (pt.isArray() && pt.size() == 2 && pt.get(0).isNumber() && pt.get(1).isNumber()) {
                        double x = pt.get(0).asDouble() * refW;
                        double y = pt.get(1).asDouble() * refH;
                        pts.add(List.of(round2(x), round2(y)));
                    }
                }
                if (pts.size() >= 3) {
                    result.put(idNode.asLong(), List.copyOf(pts));
                }
            }
        } catch (JacksonException ignored) {
        }
        return result;
    }

    private static List<List<Double>> normalizePolygon(List<List<Double>> pixelPolygon, int width, int height) {
        List<List<Double>> normalized = new ArrayList<>(pixelPolygon.size());
        for (List<Double> pt : pixelPolygon) {
            double nx = Math.max(0.0, Math.min(1.0, pt.get(0) / width));
            double ny = Math.max(0.0, Math.min(1.0, pt.get(1) / height));
            normalized.add(List.of(nx, ny));
        }
        return List.copyOf(normalized);
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private ZoneEntity requireAuthorizedZone(LoginUser loginUser, Long zoneId) {
        if (zoneId == null) {
            throw WookAdminApiException.badRequest("INVALID_ZONE_ID", "zoneId가 필요합니다.");
        }
        ZoneEntity zone = zoneRepository.findById(zoneId)
                .orElseThrow(() -> WookAdminApiException.notFound("ZONE_NOT_FOUND", "구역을 찾을 수 없습니다."));
        accessChecker.checkAdminBranch(loginUser, zone.getFloor().getBranch().getBranchId());
        return zone;
    }

    private List<SeatEntity> loadSortedActiveSeats(Long zoneId, String zoneName) {
        List<SeatEntity> seats = new ArrayList<>(seatRepository.findAllByZone_ZoneId(zoneId));
        seats.sort(Comparator.comparing(
                        (SeatEntity s) -> WookPersistenceV2Service.canonicalSeatNo(s.getSeatNo(), zoneName),
                        WookSeatPhotoReplacementService::compareCanonical)
                .thenComparing(SeatEntity::getSeatId));
        return seats;
    }

    private ValidatedFile validateUploadedImage(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw WookAdminApiException.badRequest("INVALID_FILE", "분석할 주차장 사진 파일이 필요합니다.");
        }
        if (file.getSize() > maxImageBytes) {
            throw new WookAdminApiException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE",
                    "업로드 가능한 사진 크기를 초과했습니다.");
        }
        String originalName = file.getOriginalFilename() == null ? "zone.jpg" : file.getOriginalFilename().trim();
        String lowerName = originalName.toLowerCase(Locale.ROOT);
        String contentType = file.getContentType() == null ? "" : file.getContentType().trim().toLowerCase(Locale.ROOT);
        boolean ctAllowed = ALLOWED_CONTENT_TYPES.contains(contentType);
        boolean extAllowed = ALLOWED_EXTENSIONS.stream().anyMatch(lowerName::endsWith);
        if (!ctAllowed && !extAllowed) {
            throw new WookAdminApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE",
                    "JPEG, PNG, WEBP 이미지 파일만 업로드할 수 있습니다.");
        }
        try {
            byte[] bytes = file.getBytes();
            if (bytes.length > maxImageBytes) {
                throw new WookAdminApiException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE",
                        "업로드 가능한 사진 크기를 초과했습니다.");
            }
            String safeCt = ctAllowed ? contentType : "image/jpeg";
            return new ValidatedFile(bytes, originalName.isEmpty() ? "zone.jpg" : originalName, safeCt, sha256(bytes));
        } catch (IOException e) {
            throw WookAdminApiException.badRequest("INVALID_FILE", "업로드 파일을 읽을 수 없습니다.");
        }
    }

    private static int compareCanonical(String a, String b) {
        boolean aNum = DIGITS_ONLY.matcher(a).matches();
        boolean bNum = DIGITS_ONLY.matcher(b).matches();
        if (aNum && bNum) {
            return Long.compare(Long.parseLong(a), Long.parseLong(b));
        }
        return a.compareTo(b);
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

    private String writeJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new IllegalStateException("JSON 직렬화에 실패했습니다.", e);
        }
    }

    private <T> T readJson(String json, Class<T> type) {
        try {
            return jsonMapper.readValue(json, type);
        } catch (JacksonException e) {
            throw new IllegalStateException("JSON 역직렬화에 실패했습니다.", e);
        }
    }

    private static String sha256(String input) {
        return sha256(input.getBytes(UTF_8));
    }

    private static String sha256(byte[] input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private LocalDateTime nowSeoul() {
        return ZonedDateTime.now(clock).withZoneSameInstant(WookAdminConfig.SEOUL).toLocalDateTime();
    }

    private static OffsetDateTime toSeoulOffset(LocalDateTime dt) {
        return dt == null ? null : dt.atZone(WookAdminConfig.SEOUL).toOffsetDateTime();
    }

    private record ValidatedFile(byte[] bytes, String filename, String contentType, String sha256) {
    }

    private record AnalysisRegistration(
            String analysisId,
            String zoneName,
            long baseRevision,
            PhotoAnalysisResponse replayedResponse) {
        static AnalysisRegistration created(String analysisId, String zoneName, long baseRevision) {
            return new AnalysisRegistration(analysisId, zoneName, baseRevision, null);
        }

        static AnalysisRegistration replayed(PhotoAnalysisResponse response) {
            return new AnalysisRegistration(null, null, 0L, response);
        }
    }

    private record PreviewComputation(
            LayoutDiff diff,
            List<SeatConflict> conflicts,
            boolean mappingRequiresReview) {
    }

    public record PhotoLayoutSeat(
            @com.fasterxml.jackson.annotation.JsonProperty("seat_id") Long seatId,
            @com.fasterxml.jackson.annotation.JsonProperty("seat_no") String seatNo,
            @com.fasterxml.jackson.annotation.JsonProperty("canonical_no") String canonicalNo,
            List<List<Double>> polygon,
            Double confidence) {
    }

    public record StoredAnalysisPayload(
            ImageSize imageSize,
            List<DetectedSeatItem> seats,
            boolean mappingRequiresReview) {
    }
}
