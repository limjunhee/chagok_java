package com.example.chagok.admin.service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.admin.config.WookAdminConfig;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ParkingHistoryItem;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.ParkingHistoryPageResponse;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.parking_seat.model.entity.SeatEntity;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class WookParkingHistoryService {

    private static final int MAX_PAGE_SIZE = 100;

    private final AccessChecker accessChecker;
    private final EntityManager entityManager;
    private final Clock clock;

    public ParkingHistoryPageResponse getHistory(
            LoginUser loginUser,
            LocalDate from,
            LocalDate to,
            String keyword,
            Long floorId,
            Long zoneId,
            RecordStatus status,
            boolean forcedOnly,
            int page,
            int size) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        Long branchId = admin.getBranch().getBranchId();

        if (page < 0) {
            throw WookAdminApiException.badRequest("INVALID_PAGE", "page는 0 이상이어야 합니다.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw WookAdminApiException.badRequest(
                    "INVALID_PAGE_SIZE", "size는 1 이상 " + MAX_PAGE_SIZE + " 이하여야 합니다.");
        }

        LocalDate todaySeoul = ZonedDateTime.now(clock).withZoneSameInstant(WookAdminConfig.SEOUL).toLocalDate();
        LocalDate endDate = to != null ? to : todaySeoul;
        LocalDate startDate = from != null ? from : endDate.minusDays(6);
        if (startDate.isAfter(endDate)) {
            throw WookAdminApiException.badRequest("INVALID_DATE_RANGE", "from은 to보다 늦을 수 없습니다.");
        }

        if (forcedOnly) {
            return new ParkingHistoryPageResponse(List.of(), page, size, 0L, 0);
        }

        LocalDateTime startAt = startDate.atStartOfDay();
        LocalDateTime endExclusive = endDate.plusDays(1).atStartOfDay();
        String platePattern = normalizePlatePattern(keyword);

        StringBuilder whereClause = new StringBuilder("""
                 from ParkingRecordEntity r
                 join r.vehicle v
                 left join r.seat s
                 left join s.zone z
                 left join z.floor f
                 where r.branch.branchId = :branchId
                   and coalesce(r.exitTime, r.entryTime) >= :startAt
                   and coalesce(r.exitTime, r.entryTime) < :endExclusive
                """);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("branchId", branchId);
        params.put("startAt", startAt);
        params.put("endExclusive", endExclusive);

        if (platePattern != null) {
            whereClause.append(" and lower(replace(v.plateNumber, ' ', '')) like :platePattern ");
            params.put("platePattern", platePattern);
        }
        if (floorId != null) {
            whereClause.append(" and f.floorId = :floorId ");
            params.put("floorId", floorId);
        }
        if (zoneId != null) {
            whereClause.append(" and z.zoneId = :zoneId ");
            params.put("zoneId", zoneId);
        }
        if (status != null) {
            whereClause.append(" and r.status = :status ");
            params.put("status", status);
        }

        TypedQuery<Long> countQuery = entityManager.createQuery("select count(r)" + whereClause, Long.class);
        params.forEach(countQuery::setParameter);
        long totalElements = countQuery.getSingleResult();
        int totalPages = totalElements == 0 ? 0 : (int) Math.ceil((double) totalElements / size);

        if (totalElements == 0 || (long) page * size >= totalElements) {
            return new ParkingHistoryPageResponse(List.of(), page, size, totalElements, totalPages);
        }

        TypedQuery<Long> idQuery = entityManager.createQuery(
                "select r.recordId" + whereClause
                        + " order by coalesce(r.exitTime, r.entryTime) desc, r.recordId desc",
                Long.class);
        params.forEach(idQuery::setParameter);
        idQuery.setFirstResult(page * size);
        idQuery.setMaxResults(size);
        List<Long> pageIds = idQuery.getResultList();
        if (pageIds.isEmpty()) {
            return new ParkingHistoryPageResponse(List.of(), page, size, totalElements, totalPages);
        }

        List<ParkingRecordEntity> fetched = entityManager.createQuery("""
                select r
                from ParkingRecordEntity r
                join fetch r.branch b
                join fetch r.vehicle v
                left join fetch r.seat s
                left join fetch s.zone z
                left join fetch z.floor f
                where r.recordId in :ids
                """, ParkingRecordEntity.class)
                .setParameter("ids", pageIds)
                .getResultList();

        Map<Long, ParkingRecordEntity> recordById = new HashMap<>(fetched.size());
        for (ParkingRecordEntity r : fetched) {
            recordById.put(r.getRecordId(), r);
        }

        List<ParkingHistoryItem> items = new ArrayList<>(pageIds.size());
        for (Long recordId : pageIds) {
            ParkingRecordEntity record = recordById.get(recordId);
            if (record != null) {
                items.add(toHistoryItem(record));
            }
        }

        return new ParkingHistoryPageResponse(items, page, size, totalElements, totalPages);
    }

    private static ParkingHistoryItem toHistoryItem(ParkingRecordEntity record) {
        SeatEntity seat = record.getSeat();
        String branchName = record.getBranch() == null ? null : record.getBranch().getName();
        String floorName = (seat != null && seat.getZone() != null && seat.getZone().getFloor() != null)
                ? seat.getZone().getFloor().getFloorName()
                : null;
        String zoneName = (seat != null && seat.getZone() != null) ? seat.getZone().getZoneName() : null;
        String seatNo = seat == null ? null : seat.getSeatNo();

        LocalDateTime entryLocal = record.getEntryTime();
        LocalDateTime exitLocal = record.getExitTime();
        LocalDateTime eventLocal = exitLocal != null ? exitLocal : entryLocal;
        Long durationSeconds = exitLocal != null
                ? Math.max(0L, Duration.between(entryLocal, exitLocal).getSeconds())
                : null;

        return new ParkingHistoryItem(
                record.getRecordId(),
                record.getVehicle().getVehicleId(),
                record.getVehicle().getPlateNumber(),
                branchName,
                floorName,
                zoneName,
                seatNo,
                toSeoulOffset(entryLocal),
                toSeoulOffset(exitLocal),
                toSeoulOffset(eventLocal),
                durationSeconds,
                record.getStatus(),
                exitLocal == null ? null : "NORMAL",
                null,
                null,
                null);
    }

    private static String normalizePlatePattern(String keyword) {
        if (keyword == null) {
            return null;
        }
        String cleaned = keyword.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        return cleaned.isEmpty() ? null : "%" + cleaned + "%";
    }

    private static OffsetDateTime toSeoulOffset(LocalDateTime dt) {
        return dt == null ? null : dt.atZone(WookAdminConfig.SEOUL).toOffsetDateTime();
    }
}
