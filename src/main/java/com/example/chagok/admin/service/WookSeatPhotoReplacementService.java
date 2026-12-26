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
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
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
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.WookParkingManagementRepository;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 사진 기반 주차면 등록·수정 서비스 (단순화 구조).
 * - 구역에 주차 중인 차량/미출차 기록/차량 연결이 0건일 때만 등록·수정 가능.
 * - 사진 분석 미리보기는 서버 메모리에 보관하며 DB 테이블(wook_seat_photo_analysis 등)을 사용하지 않는다.
 * - 구역이 비어 있으므로 기존 주차면을 삭제 후 신규 주차면을 생성하고 parking_zone_layout에 좌표를 저장한다.
 */
@Service
public class WookSeatPhotoReplacementService {

    private static final Duration ANALYSIS_TTL = Duration.ofMinutes(30);
    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "image/jpeg", "image/jpg", "image/png", "image/webp");
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(".jpg", ".jpeg", ".png", ".webp");
    private static final Pattern DIGITS_ONLY = Pattern.compile("[0-9]+");

    private final AccessChecker accessChecker;
    private final ZoneRepository zoneRepository;
    private final SeatRepository seatRepository;
    private final WookZoneLayoutV2Repository zoneLayoutRepository;
    private final WookParkingManagementRepository managementRepository;
    private final WookSeatPhotoAnalysisClient analysisClient;
    private final NotificationService notificationService;
    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final long maxImageBytes;

    private final ConcurrentHashMap<String, InMemoryPhotoAnalysis> analysesById = new ConcurrentHashMap<>();

    public WookSeatPhotoReplacementService(
            AccessChecker accessChecker,
            ZoneRepository zoneRepository,
            SeatRepository seatRepository,
            WookZoneLayoutV2Repository zoneLayoutRepository,
            WookParkingManagementRepository managementRepository,
            WookSeatPhotoAnalysisClient analysisClient,
            NotificationService notificationService,
            JsonMapper jsonMapper,
            Clock clock,
            @Value("${app.wook-seat-photo.max-bytes:20971520}") long maxImageBytes) {
        this.accessChecker = accessChecker;
        this.zoneRepository = zoneRepository;
        this.seatRepository = seatRepository;
        this.zoneLayoutRepository = zoneLayoutRepository;
        this.managementRepository = managementRepository;
        this.analysisClient = analysisClient;
        this.notificationService = notificationService;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
        this.maxImageBytes = maxImageBytes;
    }

    @Transactional(readOnly = true)
    public ZoneLayoutResponse getZoneLayout(LoginUser loginUser, Long zoneId) {
        ZoneEntity zone = requireAuthorizedZone(loginUser, zoneId);
        WookZoneLayoutV2Entity layout = zoneLayoutRepository.findById(zoneId).orElse(null);
        List<SeatEntity> seats = loadSortedSeats(zoneId, zone.getZoneName());
        List<LayoutSeatItem> seatItems = buildLayoutSeatItems(seats, layout);

        return new ZoneLayoutResponse(
                zone.getZoneId(),
                zone.getFloor().getFloorId(),
                layout == null ? 0L : 1L,
                layout == null ? null : layout.getReferenceWidth(),
                layout == null ? null : layout.getReferenceHeight(),
                seatItems);
    }

    public PhotoAnalysisResponse analyzeZonePhoto(
            LoginUser loginUser,
            Long zoneId,
            MultipartFile file,
            String rawRequestId,
            Long expectedRevision) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        ZoneEntity zone = requireAuthorizedZone(loginUser, zoneId);
        parseUuid(rawRequestId, "requestId");
        ValidatedFile validatedFile = validateUploadedImage(file);

        String analysisId = UUID.randomUUID().toString();
        PythonPhotoAnalysisResult pyResult = analysisClient.analyze(
                validatedFile.bytes(),
                validatedFile.filename(),
                validatedFile.contentType(),
                analysisId,
                zoneId,
                zone.getZoneName());

        List<SeatEntity> currentSeats = loadSortedSeats(zoneId, zone.getZoneName());
        List<SeatConflict> conflicts = collectSeatConflicts(currentSeats);
        List<DiffEntry> added = pyResult.seats().stream()
                .map(d -> new DiffEntry(d.detectedId(), null, d.seatNo()))
                .toList();
        List<DiffEntry> removed = currentSeats.stream()
                .map(s -> new DiffEntry(null, s.getSeatId(), s.getSeatNo()))
                .toList();

        LocalDateTime expiresAt = nowSeoul().plus(ANALYSIS_TTL);
        pruneExpiredAnalyses();
        analysesById.put(analysisId, new InMemoryPhotoAnalysis(
                analysisId,
                zoneId,
                zone.getFloor().getBranch().getBranchId(),
                admin.getAdminId(),
                pyResult.imageSize(),
                pyResult.seats(),
                expiresAt));

        long baseRevision = expectedRevision != null && expectedRevision >= 0 ? expectedRevision : 0L;
        return new PhotoAnalysisResponse(
                analysisId,
                zoneId,
                baseRevision,
                true,
                toSeoulOffset(expiresAt),
                pyResult.imageSize(),
                pyResult.seats(),
                new LayoutDiff(added, List.of(), removed),
                conflicts,
                !conflicts.isEmpty());
    }

    /**
     * 구역에 주차 중인 차량/미출차 기록이 0건일 때만 등록 또는 수정(기존 면 삭제 후 재생성)을 허용한다.
     */
    @Transactional
    public ReplaceLayoutResponse replaceZoneLayout(
            LoginUser loginUser, Long zoneId, ReplaceLayoutRequest request) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        if (request == null) {
            throw WookAdminApiException.badRequest("INVALID_REQUEST", "주차면 등록 요청 본문이 필요합니다.");
        }
        parseUuid(request.requestId(), "requestId");
        String analysisId = parseUuid(request.analysisId(), "analysisId");

        ZoneEntity zone = managementRepository.findZoneByIdForUpdate(zoneId)
                .orElseThrow(() -> WookAdminApiException.notFound("ZONE_NOT_FOUND", "구역을 찾을 수 없습니다."));
        Long branchId = zone.getFloor().getBranch().getBranchId();
        accessChecker.checkAdminBranch(loginUser, branchId);

        InMemoryPhotoAnalysis analysis = analysesById.get(analysisId);
        if (analysis == null) {
            throw WookAdminApiException.notFound("ANALYSIS_NOT_FOUND", "사진 분석 결과를 찾을 수 없습니다. 다시 분석해 주세요.");
        }
        if (!analysis.adminId.equals(admin.getAdminId()) || !analysis.branchId.equals(branchId)) {
            throw WookAdminApiException.forbidden("FORBIDDEN", "본인이 요청한 담당 지점의 분석 결과만 적용할 수 있습니다.");
        }
        if (!analysis.zoneId.equals(zoneId)) {
            throw WookAdminApiException.badRequest("ANALYSIS_ZONE_MISMATCH", "분석 결과의 구역과 요청 구역이 다릅니다.");
        }
        if (!analysis.expiresAt.isAfter(nowSeoul())) {
            analysesById.remove(analysisId);
            throw WookAdminApiException.conflict("ANALYSIS_EXPIRED", "분석 결과의 유효기간이 만료되었습니다. 다시 분석해 주세요.");
        }

        // 구역의 현재 주차면을 잠그고 차량/미출차 기록이 1건이라도 있으면 수정 차단
        List<SeatEntity> currentSeats = managementRepository.findActiveSeatsByZoneForUpdate(zoneId);
        List<SeatConflict> conflicts = collectSeatConflicts(currentSeats);
        if (!conflicts.isEmpty()) {
            throw WookAdminApiException.conflict(
                    "ZONE_NOT_EMPTY",
                    "구역에 주차 중이거나 연결된 차량이 있어 주차면을 수정할 수 없습니다. 차량이 모두 없는 상태에서 다시 시도해 주세요.",
                    Map.of("conflicts", conflicts));
        }

        // 구역이 완전히 비어 있으므로 기존 주차면 삭제(과거 완료 기록은 FK ON DELETE SET NULL로 보존) 후 신규 생성
        int removedCount = currentSeats.size();
        if (!currentSeats.isEmpty()) {
            seatRepository.deleteAll(currentSeats);
            seatRepository.flush();
        }

        // mappings가 전달되면 해당 detectedId 목록 사용, 없으면 분석된 전체 detectedSeats 사용
        List<DetectedSeatItem> seatsToCreate = resolveDetectedSeatsToCreate(analysis.seats, request.mappings());
        List<SeatEntity> addedSeats = new ArrayList<>(seatsToCreate.size());
        Map<String, SeatEntity> seatByDetectedId = new LinkedHashMap<>();
        for (DetectedSeatItem detected : seatsToCreate) {
            SeatEntity created = new SeatEntity(zone, detected.seatNo(), SeatType.NORMAL);
            addedSeats.add(created);
            seatByDetectedId.put(detected.detectedId(), created);
        }
        if (!addedSeats.isEmpty()) {
            seatRepository.saveAllAndFlush(addedSeats);
        }

        // parking_zone_layout에 정규화 좌표 [0, 1] 저장
        int refW = analysis.imageSize.width();
        int refH = analysis.imageSize.height();
        List<PhotoLayoutSeat> normalizedLayoutSeats = new ArrayList<>(seatsToCreate.size());
        for (DetectedSeatItem detected : seatsToCreate) {
            SeatEntity seat = seatByDetectedId.get(detected.detectedId());
            String canonical = WookPersistenceV2Service.canonicalSeatNo(seat.getSeatNo(), zone.getZoneName());
            List<List<Double>> normPoly = normalizePolygon(detected.polygon(), refW, refH);
            normalizedLayoutSeats.add(new PhotoLayoutSeat(
                    seat.getSeatId(), seat.getSeatNo(), canonical, normPoly, detected.confidence()));
        }
        normalizedLayoutSeats.sort(Comparator.comparing(PhotoLayoutSeat::canonicalNo, WookSeatPhotoReplacementService::compareCanonical)
                .thenComparing(PhotoLayoutSeat::seatId));

        String seatsJson = writeJson(normalizedLayoutSeats);
        WookZoneLayoutV2Entity currentLayout = zoneLayoutRepository.findById(zoneId).orElse(null);
        WookZoneLayoutV2Entity layoutEntity = currentLayout != null
                ? currentLayout
                : WookZoneLayoutV2Entity.builder()
                        .zoneId(zoneId)
                        .referenceWidth(refW)
                        .referenceHeight(refH)
                        .seatsJson(seatsJson)
                        .build();
        layoutEntity.setReferenceWidth(refW);
        layoutEntity.setReferenceHeight(refH);
        layoutEntity.setSeatsJson(seatsJson);
        zoneLayoutRepository.saveAndFlush(layoutEntity);

        analysesById.remove(analysisId);

        List<SeatEntity> finalSortedSeats = loadSortedSeats(zoneId, zone.getZoneName());
        List<LayoutSeatItem> seatItems = buildLayoutSeatItems(finalSortedSeats, layoutEntity);
        notificationService.signalBranchAdmins(branchId, NotificationService.PARKING_CHANGED);

        return new ReplaceLayoutResponse(
                zoneId,
                1L,
                addedSeats.size(),
                0,
                removedCount,
                seatItems);
    }

    private List<DetectedSeatItem> resolveDetectedSeatsToCreate(
            List<DetectedSeatItem> detectedSeats, List<SeatMappingInput> mappings) {
        if (mappings == null || mappings.isEmpty()) {
            return detectedSeats;
        }
        Map<String, DetectedSeatItem> byId = new LinkedHashMap<>();
        for (DetectedSeatItem d : detectedSeats) {
            byId.put(d.detectedId(), d);
        }
        List<DetectedSeatItem> selected = new ArrayList<>(mappings.size());
        Set<String> seen = new HashSet<>();
        for (SeatMappingInput input : mappings) {
            if (input == null || input.detectedId() == null || input.detectedId().isBlank()) {
                throw WookAdminApiException.badRequest("INVALID_MAPPINGS", "mappings에 유효하지 않은 detectedId가 있습니다.");
            }
            String did = input.detectedId().trim();
            DetectedSeatItem item = byId.get(did);
            if (item == null) {
                throw WookAdminApiException.badRequest("INVALID_MAPPINGS", "분석 결과에 없는 detectedId입니다: " + did);
            }
            if (!seen.add(did)) {
                throw WookAdminApiException.badRequest("DUPLICATE_MAPPING", "중복된 detectedId 매핑입니다: " + did);
            }
            selected.add(item);
        }
        return selected;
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

    private void pruneExpiredAnalyses() {
        LocalDateTime now = nowSeoul();
        analysesById.entrySet().removeIf(e -> !e.getValue().expiresAt.isAfter(now));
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

    private List<SeatEntity> loadSortedSeats(Long zoneId, String zoneName) {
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
            throw new WookAdminApiException(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE",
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
                throw new WookAdminApiException(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE",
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

    private record InMemoryPhotoAnalysis(
            String analysisId,
            Long zoneId,
            Long branchId,
            Long adminId,
            ImageSize imageSize,
            List<DetectedSeatItem> seats,
            LocalDateTime expiresAt) {
    }

    public record PhotoLayoutSeat(
            @com.fasterxml.jackson.annotation.JsonProperty("seat_id") Long seatId,
            @com.fasterxml.jackson.annotation.JsonProperty("seat_no") String seatNo,
            @com.fasterxml.jackson.annotation.JsonProperty("canonical_no") String canonicalNo,
            List<List<Double>> polygon,
            Double confidence) {
    }
}
