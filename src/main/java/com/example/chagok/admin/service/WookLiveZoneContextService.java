package com.example.chagok.admin.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.ParkingContext;
import com.example.chagok.admin.model.dto.WookLiveAnalysisDtos.ParkingContextSeat;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.admin.model.entity.WookZoneLayoutV2Entity;
import com.example.chagok.admin.repository.WookZoneLayoutV2Repository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.parking_seat.repository.SeatRepository;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;

import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class WookLiveZoneContextService {

    private static final Pattern DIGITS_ONLY = Pattern.compile("[0-9]+");

    private final AccessChecker accessChecker;
    private final ZoneRepository zoneRepository;
    private final SeatRepository seatRepository;
    private final WookZoneLayoutV2Repository zoneLayoutRepository;
    private final JsonMapper jsonMapper;

    @Transactional(readOnly = true)
    public void verifyAdmin(LoginUser loginUser) {
        accessChecker.findAdmin(loginUser);
    }

    @Transactional(readOnly = true)
    public void verifyAdminSessionOwnership(LoginUser loginUser, Long ownerAdminId, Long branchId) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        accessChecker.checkAdminBranch(loginUser, branchId);
        if (!admin.getAdminId().equals(ownerAdminId)) {
            throw WookLiveAnalysisException.forbidden(
                    "LIVE_SESSION_FORBIDDEN", "본인이 시작한 실시간 분석 세션만 접근할 수 있습니다.");
        }
    }

    @Transactional(readOnly = true)
    public AuthorizedAdminBranch resolveAuthorizedAdmin(LoginUser loginUser, Long requestedBranchId) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        Long adminBranchId = admin.getBranch().getBranchId();
        if (requestedBranchId != null) {
            accessChecker.checkAdminBranch(loginUser, requestedBranchId);
            return new AuthorizedAdminBranch(admin.getAdminId(), requestedBranchId);
        }
        return new AuthorizedAdminBranch(admin.getAdminId(), adminBranchId);
    }

    @Transactional(readOnly = true)
    public AuthorizedLiveZoneContext loadAuthorizedZoneContext(LoginUser loginUser, Long zoneId) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        if (zoneId == null) {
            throw WookLiveAnalysisException.badRequest("INVALID_ZONE_ID", "zoneId가 필요합니다.");
        }

        ZoneEntity zone = zoneRepository.findById(zoneId)
                .orElseThrow(() -> WookLiveAnalysisException.notFound("ZONE_NOT_FOUND", "구역을 찾을 수 없습니다."));
        Long floorId = zone.getFloor().getFloorId();
        Long branchId = zone.getFloor().getBranch().getBranchId();
        accessChecker.checkAdminBranch(loginUser, branchId);

        List<SeatEntity> seatEntities = seatRepository.findAllByZone_ZoneId(zoneId);
        if (seatEntities.isEmpty()) {
            throw WookLiveAnalysisException.unprocessable("ZONE_SEATS_EMPTY", "해당 구역에 등록된 주차면이 없습니다.");
        }

        Map<Long, String> seatNosById = new LinkedHashMap<>(seatEntities.size());
        Map<Long, String> canonicalById = new HashMap<>(seatEntities.size());
        Set<String> seenCanonical = new HashSet<>(seatEntities.size());
        Set<Long> activeSeatIds = new HashSet<>(seatEntities.size());

        for (SeatEntity seat : seatEntities) {
            String seatNo = seat.getSeatNo();
            if (seatNo == null || seatNo.isBlank()) {
                throw WookLiveAnalysisException.unprocessable(
                        "INVALID_ZONE_SEAT", "구역에 번호가 비어 있는 주차면이 포함되어 있습니다.");
            }
            String canonical = WookPersistenceV2Service.canonicalSeatNo(seatNo, zone.getZoneName());
            if (!seenCanonical.add(canonical)) {
                throw WookLiveAnalysisException.conflict(
                        "DUPLICATE_CANONICAL_SEAT_NO",
                        "구역 내 정규화 주차면 번호(" + canonical + ")가 중복되어 실시간 분석을 시작할 수 없습니다.");
            }
            seatNosById.put(seat.getSeatId(), seatNo);
            canonicalById.put(seat.getSeatId(), canonical);
            if (seat.isActive() && !seat.isRetired() && zone.isActive() && zone.getFloor().isActive()) {
                activeSeatIds.add(seat.getSeatId());
            }
        }

        WookZoneLayoutV2Entity layoutEntity = zoneLayoutRepository.findById(zoneId)
                .orElseThrow(() -> WookLiveAnalysisException.unprocessable(
                        "LAYOUT_NOT_REGISTERED",
                        "해당 구역에 등록된 주차면 배치가 없습니다. 먼저 주차면 배치를 등록해 주세요."));

        ParkingContext parkingContext = buildValidatedParkingContext(
                zoneId, layoutEntity, seatNosById, canonicalById);

        return new AuthorizedLiveZoneContext(
                admin.getAdminId(),
                branchId,
                floorId,
                zoneId,
                zone.getZoneName(),
                Map.copyOf(seatNosById),
                Set.copyOf(activeSeatIds),
                parkingContext);
    }

    private ParkingContext buildValidatedParkingContext(
            Long zoneId,
            WookZoneLayoutV2Entity layoutEntity,
            Map<Long, String> seatNosById,
            Map<Long, String> canonicalById) {
        if (!zoneId.equals(layoutEntity.getZoneId())) {
            throw WookLiveAnalysisException.unprocessable(
                    "LAYOUT_MISMATCH", "등록된 배치의 zone_id가 요청 구역과 일치하지 않습니다.");
        }
        Integer refW = layoutEntity.getReferenceWidth();
        Integer refH = layoutEntity.getReferenceHeight();
        if (refW == null || refH == null || refW <= 0 || refH <= 0) {
            throw WookLiveAnalysisException.unprocessable(
                    "LAYOUT_MISMATCH", "등록된 배치의 기준 해상도(reference_width/height)가 올바르지 않습니다.");
        }
        String seatsJson = layoutEntity.getSeatsJson();
        if (seatsJson == null || seatsJson.isBlank()) {
            throw WookLiveAnalysisException.unprocessable(
                    "LAYOUT_MISMATCH", "등록된 배치의 주차면 좌표 정보가 비어 있습니다.");
        }

        JsonNode seatsNode;
        try {
            seatsNode = jsonMapper.readTree(seatsJson);
        } catch (JacksonException e) {
            throw WookLiveAnalysisException.unprocessable(
                    "LAYOUT_MISMATCH", "등록된 배치 JSON을 해석할 수 없습니다.");
        }
        if (!seatsNode.isArray() || seatsNode.isEmpty()) {
            throw WookLiveAnalysisException.unprocessable(
                    "LAYOUT_MISMATCH", "등록된 배치의 주차면 목록이 비어 있습니다.");
        }

        List<ParkingContextSeat> validatedSeats = new ArrayList<>(seatsNode.size());
        Set<Long> seenSeatIds = new HashSet<>(seatsNode.size());
        for (JsonNode seatNode : seatsNode) {
            if (!seatNode.isObject()) {
                throw WookLiveAnalysisException.unprocessable(
                        "LAYOUT_MISMATCH", "등록된 배치의 주차면 항목 형식이 올바르지 않습니다.");
            }
            JsonNode seatIdNode = seatNode.path("seat_id");
            if (!seatIdNode.isIntegralNumber()) {
                throw WookLiveAnalysisException.unprocessable(
                        "LAYOUT_MISMATCH", "등록된 배치에 올바른 seat_id가 없습니다.");
            }
            long seatId = seatIdNode.asLong();
            String expectedSeatNo = seatNosById.get(seatId);
            if (expectedSeatNo == null) {
                throw WookLiveAnalysisException.unprocessable(
                        "LAYOUT_MISMATCH",
                        "등록된 배치에 현재 구역에 없는 주차면(seat_id=" + seatId + ")이 포함되어 있습니다.");
            }
            if (!seenSeatIds.add(seatId)) {
                throw WookLiveAnalysisException.unprocessable(
                        "LAYOUT_MISMATCH",
                        "등록된 배치에 중복된 주차면(seat_id=" + seatId + ")이 포함되어 있습니다.");
            }
            String layoutSeatNo = seatNode.path("seat_no").asString("");
            if (!expectedSeatNo.equals(layoutSeatNo)) {
                throw WookLiveAnalysisException.unprocessable(
                        "LAYOUT_MISMATCH",
                        "등록된 배치의 주차면 번호가 현재 DB와 일치하지 않습니다(seat_id="
                                + seatId + ", expected=" + expectedSeatNo + ", actual=" + layoutSeatNo + ").");
            }
            JsonNode canonicalNode = seatNode.path("canonical_no");
            if (canonicalNode.isString() && !canonicalNode.asString().isBlank()) {
                String expectedCanonical = canonicalById.get(seatId);
                if (!expectedCanonical.equals(canonicalNode.asString())) {
                    throw WookLiveAnalysisException.unprocessable(
                            "LAYOUT_MISMATCH",
                            "등록된 배치의 정규화 번호가 현재 DB와 일치하지 않습니다(seat_id=" + seatId + ").");
                }
            }
            List<List<Double>> polygon;
            try {
                polygon = validateNormalizedPolygon(seatId, seatNode.path("polygon"));
            } catch (IllegalArgumentException invalidPoly) {
                throw WookLiveAnalysisException.unprocessable("LAYOUT_MISMATCH", invalidPoly.getMessage());
            }
            validatedSeats.add(new ParkingContextSeat(seatId, expectedSeatNo, polygon));
        }

        if (seenSeatIds.size() != seatNosById.size()) {
            throw WookLiveAnalysisException.unprocessable(
                    "LAYOUT_MISMATCH",
                    "등록된 배치 주차면 개수(" + seenSeatIds.size() + ")가 현재 구역 DB 주차면 개수("
                            + seatNosById.size() + ")와 일치하지 않습니다.");
        }

        validatedSeats.sort(Comparator.comparing(
                        (ParkingContextSeat s) -> canonicalById.get(s.seatId()),
                        WookLiveZoneContextService::compareCanonical)
                .thenComparing(ParkingContextSeat::seatId));

        return new ParkingContext(zoneId, refW, refH, List.copyOf(validatedSeats));
    }

    public static void validateLayoutReadyData(Map<Long, String> zoneSeatNosById, JsonNode data) {
        if (data == null || !data.isObject()) {
            throw new IllegalArgumentException("layout_ready data가 JSON 객체가 아닙니다.");
        }
        JsonNode widthNode = data.path("source_width");
        JsonNode heightNode = data.path("source_height");
        if (!widthNode.isIntegralNumber() || !heightNode.isIntegralNumber()
                || widthNode.asInt() <= 0 || heightNode.asInt() <= 0) {
            throw new IllegalArgumentException("layout_ready의 source_width/source_height가 올바르지 않습니다.");
        }
        JsonNode seatsNode = data.path("seats");
        if (!seatsNode.isArray() || seatsNode.isEmpty()) {
            throw new IllegalArgumentException("layout_ready의 seats 목록이 비어 있습니다.");
        }
        Set<Long> seenSeatIds = new HashSet<>(seatsNode.size());
        for (JsonNode seatNode : seatsNode) {
            if (!seatNode.isObject()) {
                throw new IllegalArgumentException("layout_ready의 seat 항목 형식이 올바르지 않습니다.");
            }
            JsonNode seatIdNode = seatNode.path("seat_id");
            if (!seatIdNode.isIntegralNumber()) {
                throw new IllegalArgumentException("layout_ready의 seat_id가 올바르지 않습니다.");
            }
            long seatId = seatIdNode.asLong();
            String expectedSeatNo = zoneSeatNosById.get(seatId);
            if (expectedSeatNo == null) {
                throw new IllegalArgumentException("layout_ready에 구역 외 seat_id가 포함되어 있습니다: " + seatId);
            }
            if (!seenSeatIds.add(seatId)) {
                throw new IllegalArgumentException("layout_ready에 중복된 seat_id가 포함되어 있습니다: " + seatId);
            }
            String seatNo = seatNode.path("seat_no").asString("");
            if (!expectedSeatNo.equals(seatNo)) {
                throw new IllegalArgumentException(
                        "layout_ready의 seat_no가 DB와 일치하지 않습니다(seat_id=" + seatId + ").");
            }
            validateNormalizedPolygon(seatId, seatNode.path("polygon"));
        }
        if (seenSeatIds.size() != zoneSeatNosById.size()) {
            throw new IllegalArgumentException(
                    "layout_ready 주차면 개수(" + seenSeatIds.size() + ")가 구역 DB 주차면 개수("
                            + zoneSeatNosById.size() + ")와 일치하지 않습니다.");
        }
    }

    public static List<List<Double>> validateNormalizedPolygon(long seatId, JsonNode polygonNode) {
        if (polygonNode == null || !polygonNode.isArray() || polygonNode.size() < 3) {
            throw new IllegalArgumentException(
                    "seat_id=" + seatId + "의 polygon은 최소 3개 이상의 꼭짓점이 필요합니다.");
        }
        List<List<Double>> points = new ArrayList<>(polygonNode.size());
        for (JsonNode point : polygonNode) {
            if (!point.isArray() || point.size() != 2 || !point.get(0).isNumber() || !point.get(1).isNumber()) {
                throw new IllegalArgumentException(
                        "seat_id=" + seatId + "의 polygon 좌표 형식이 올바르지 않습니다.");
            }
            double x = point.get(0).asDouble();
            double y = point.get(1).asDouble();
            if (!Double.isFinite(x) || !Double.isFinite(y) || x < 0.0 || x > 1.0 || y < 0.0 || y > 1.0) {
                throw new IllegalArgumentException(
                        "seat_id=" + seatId + "의 polygon 좌표는 [0, 1] 정규화 범위여야 합니다.");
            }
            points.add(List.of(x, y));
        }
        return List.copyOf(points);
    }

    private static int compareCanonical(String a, String b) {
        boolean aNum = DIGITS_ONLY.matcher(a).matches();
        boolean bNum = DIGITS_ONLY.matcher(b).matches();
        if (aNum && bNum) {
            return Long.compare(Long.parseLong(a), Long.parseLong(b));
        }
        return a.compareTo(b);
    }

    public record AuthorizedAdminBranch(Long adminId, Long branchId) {
    }

    public record AuthorizedLiveZoneContext(
            Long adminId,
            Long branchId,
            Long floorId,
            Long zoneId,
            String zoneName,
            Map<Long, String> seatNosById,
            Set<Long> activeSeatIds,
            ParkingContext parkingContext) {
    }
}
