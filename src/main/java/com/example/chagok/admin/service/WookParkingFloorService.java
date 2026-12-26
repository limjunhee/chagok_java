package com.example.chagok.admin.service;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chagok.admin.config.WookAdminConfig;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.CreateFloorRequest;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.CreateZoneRequest;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.FloorItem;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.FloorListResponse;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ZoneItem;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ZoneListResponse;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookParkingIdempotencyEntity;
import com.example.chagok.admin.repository.WookParkingIdempotencyRepository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.notification.service.NotificationService;
import com.example.chagok.parking_floor.model.dto.FloorDto;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;
import com.example.chagok.parking_floor.repository.FloorRepository;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.parking_zone.repository.dto.ZoneDto;
import com.example.chagok.parking_zone.service.ZoneService;

import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class WookParkingFloorService {

    private static final String SCOPE_CREATE_FLOOR = "CREATE_FLOOR";
    private static final String SCOPE_CREATE_ZONE = "CREATE_ZONE";

    private final AccessChecker accessChecker;
    private final FloorRepository floorRepository;
    private final ZoneRepository zoneRepository;
    private final ZoneService zoneService;
    private final WookParkingIdempotencyRepository idempotencyRepository;
    private final NotificationService notificationService;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    @Transactional(readOnly = true)
    public FloorListResponse getFloors(LoginUser loginUser) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        Long branchId = admin.getBranch().getBranchId();
        List<FloorItem> items = floorRepository.findAllByBranch_BranchIdOrderByFloorOrderAsc(branchId).stream()
                .map(f -> new FloorItem(
                        f.getFloorId(),
                        f.getFloorName(),
                        f.getFloorOrder(),
                        f.getFloorType(),
                        f.getDescription(),
                        f.isActive()))
                .toList();
        return new FloorListResponse(items);
    }

    @Transactional
    public FloorDto createFloor(LoginUser loginUser, CreateFloorRequest request) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        if (request == null) {
            throw WookAdminApiException.badRequest("INVALID_REQUEST", "층 생성 요청 본문이 필요합니다.");
        }
        String requestId = parseUuid(request.requestId());
        String floorName = validateName(request.floorName(), "floorName", 10);
        if (request.floorOrder() == null) {
            throw WookAdminApiException.badRequest("INVALID_FLOOR_ORDER", "floorOrder가 필요합니다.");
        }
        FloorType floorType = request.floorType() == null ? FloorType.NORMAL : request.floorType();
        String description = validateOptionalText(request.description(), "description", 100);

        BranchEntity branch = admin.getBranch();
        Long branchId = branch.getBranchId();
        String requestHash = sha256(branchId + "|" + floorName + "|" + request.floorOrder()
                + "|" + floorType.name() + "|" + (description == null ? "" : description));

        WookParkingIdempotencyEntity existing = idempotencyRepository
                .findByAdminIdAndScopeAndRequestId(admin.getAdminId(), SCOPE_CREATE_FLOOR, requestId)
                .orElse(null);
        if (existing != null) {
            if (!existing.getRequestHash().equals(requestHash)) {
                throw WookAdminApiException.conflict(
                        "REQUEST_ID_CONFLICT", "같은 requestId로 서로 다른 층 생성 요청을 보낼 수 없습니다.");
            }
            return readJson(existing.getResponseJson(), FloorDto.class);
        }

        if (floorRepository.existsByBranch_BranchIdAndFloorName(branchId, floorName)) {
            throw WookAdminApiException.conflict("DUPLICATE_FLOOR_NAME", "해당 지점에 같은 이름의 층이 이미 존재합니다.");
        }

        FloorEntity saved;
        try {
            saved = floorRepository.saveAndFlush(FloorEntity.builder()
                    .branch(branch)
                    .floorName(floorName)
                    .floorOrder(request.floorOrder())
                    .floorType(floorType)
                    .active(true)
                    .description(description)
                    .build());
        } catch (DataIntegrityViolationException duplicate) {
            throw WookAdminApiException.conflict(
                    "DUPLICATE_FLOOR_NAME", "해당 지점에 같은 이름의 층이 이미 존재합니다.");
        }

        FloorDto dto = FloorDto.entityToDto(saved);
        saveIdempotency(admin.getAdminId(), SCOPE_CREATE_FLOOR, requestId, requestHash, dto);
        notificationService.signalBranchAdmins(branchId, NotificationService.PARKING_CHANGED);
        return dto;
    }

    @Transactional(readOnly = true)
    public ZoneListResponse getZones(LoginUser loginUser, Long floorId) {
        if (floorId == null) {
            throw WookAdminApiException.badRequest("INVALID_FLOOR_ID", "floorId가 필요합니다.");
        }
        FloorEntity floor = floorRepository.findById(floorId)
                .orElseThrow(() -> WookAdminApiException.notFound("FLOOR_NOT_FOUND", "층을 찾을 수 없습니다."));
        accessChecker.checkAdminBranch(loginUser, floor.getBranch().getBranchId());

        List<ZoneItem> items = zoneRepository.findAllByFloor_FloorId(floorId).stream()
                .sorted(Comparator.comparing(ZoneEntity::getZoneId))
                .map(z -> new ZoneItem(
                        z.getZoneId(),
                        z.getFloor().getFloorId(),
                        z.getZoneName(),
                        z.getDescription(),
                        z.isActive()))
                .toList();
        return new ZoneListResponse(items);
    }

    @Transactional
    public ZoneDto createZone(LoginUser loginUser, Long floorId, CreateZoneRequest request) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        if (floorId == null) {
            throw WookAdminApiException.badRequest("INVALID_FLOOR_ID", "floorId가 필요합니다.");
        }
        if (request == null) {
            throw WookAdminApiException.badRequest("INVALID_REQUEST", "구역 생성 요청 본문이 필요합니다.");
        }
        String requestId = parseUuid(request.requestId());
        String zoneName = validateName(request.zoneName(), "zoneName", 10);
        String description = validateOptionalText(request.description(), "description", 100);

        FloorEntity floor = floorRepository.findById(floorId)
                .orElseThrow(() -> WookAdminApiException.notFound("FLOOR_NOT_FOUND", "층을 찾을 수 없습니다."));
        Long branchId = floor.getBranch().getBranchId();
        accessChecker.checkAdminBranch(loginUser, branchId);

        String requestHash = sha256(branchId + "|" + floorId + "|" + zoneName + "|"
                + (description == null ? "" : description));
        WookParkingIdempotencyEntity existing = idempotencyRepository
                .findByAdminIdAndScopeAndRequestId(admin.getAdminId(), SCOPE_CREATE_ZONE, requestId)
                .orElse(null);
        if (existing != null) {
            if (!existing.getRequestHash().equals(requestHash)) {
                throw WookAdminApiException.conflict(
                        "REQUEST_ID_CONFLICT", "같은 requestId로 서로 다른 구역 생성 요청을 보낼 수 없습니다.");
            }
            return readJson(existing.getResponseJson(), ZoneDto.class);
        }

        ZoneDto created = zoneService.createZone(loginUser, floorId, zoneName, description);
        saveIdempotency(admin.getAdminId(), SCOPE_CREATE_ZONE, requestId, requestHash, created);
        notificationService.signalBranchAdmins(branchId, NotificationService.PARKING_CHANGED);
        return created;
    }

    private void saveIdempotency(Long adminId, String scope, String requestId, String requestHash, Object response) {
        idempotencyRepository.saveAndFlush(WookParkingIdempotencyEntity.builder()
                .adminId(adminId)
                .scope(scope)
                .requestId(requestId)
                .requestHash(requestHash)
                .responseJson(writeJson(response))
                .createdAt(nowSeoul())
                .build());
    }

    private static String parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            throw WookAdminApiException.badRequest("INVALID_REQUEST_ID", "requestId가 필요합니다.");
        }
        try {
            return UUID.fromString(raw.trim()).toString();
        } catch (IllegalArgumentException e) {
            throw WookAdminApiException.badRequest("INVALID_REQUEST_ID", "requestId는 UUID 형식이어야 합니다.");
        }
    }

    private static String validateName(String raw, String field, int maxLen) {
        if (raw == null || raw.isBlank()) {
            throw WookAdminApiException.badRequest("INVALID_INPUT", field + " 값이 필요합니다.");
        }
        String trimmed = raw.trim();
        if (trimmed.length() > maxLen) {
            throw WookAdminApiException.badRequest("INVALID_INPUT", field + "은(는) 1~" + maxLen + "자여야 합니다.");
        }
        return trimmed;
    }

    private static String validateOptionalText(String raw, String field, int maxLen) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() > maxLen) {
            throw WookAdminApiException.badRequest("INVALID_INPUT", field + "은(는) " + maxLen + "자 이하여야 합니다.");
        }
        return trimmed.isEmpty() ? null : trimmed;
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
}
