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
import com.example.chagok.admin.model.entity.WookParkingAuditEntity;
import com.example.chagok.admin.repository.WookParkingAuditRepository;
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
    private final WookParkingAuditRepository auditRepository;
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

        LocalDateTime startAt = startDate.atStartOfDay();
        LocalDateTime endExclusive = endDate.plusDays(1).atStartOfDay();
        String platePattern = normalizePlatePattern(keyword);

        // 목록과 count가 정확히 같은 FROM/WHERE 조건을 공유한다.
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
            whereClause.append("""
                     and (
                       f.floorId = :floorId
                       or exists (
                         select 1 from WookParkingAuditEntity a
                         where a.recordId = r.recordId
                           and a.eventType = :forceExitEvent
                           and a.floorId = :floorId
                       )
                     )
                    """);
            params.put("floorId", floorId);
            params.put("forceExitEvent", WookParkingAuditEntity.EVENT_ADMIN_FORCE_EXIT);
        }
        if (zoneId != null) {
            whereClause.append("""
                     and (
                       z.zoneId = :zoneId
                       or exists (
                         select 1 from WookParkingAuditEntity a
                         where a.recordId = r.recordId
                           and a.eventType = :forceExitEvent
                           and a.zoneId = :zoneId
                       )
                     )
                    """);
            params.put("zoneId", zoneId);
            params.put("forceExitEvent", WookParkingAuditEntity.EVENT_ADMIN_FORCE_EXIT);
        }
        if (status != null) {
            whereClause.append(" and r.status = :status ");
            params.put("status", status);
        }
        if (forcedOnly) {
            whereClause.append("""
                     and exists (
                       select 1 from WookParkingAuditEntity a
                       where a.recordId = r.recordId
                         and a.eventType = :forceExitEvent
                     )
                    """);
            params.put("forceExitEvent", WookParkingAuditEntity.EVENT_ADMIN_FORCE_EXIT);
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

        // N+1 없이 필요한 연관 엔티티를 한 번에 조회 (제외된 면·위치 없는 기록도 보존)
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

        Map<Long, WookParkingAuditEntity> forceAuditByRecordId = new HashMap<>();
        List<WookParkingAuditEntity> audits = auditRepository
                .findAllByEventTypeAndRecordIdInOrderByProcessedAtDescAuditIdDesc(
                        WookParkingAuditEntity.EVENT_ADMIN_FORCE_EXIT, pageIds);
        for (WookParkingAuditEntity audit : audits) {
            if (audit.getRecordId() != null) {
                forceAuditByRecordId.putIfAbsent(audit.getRecordId(), audit);
            }
        }

        List<ParkingHistoryItem> items = new ArrayList<>(pageIds.size());
        for (Long recordId : pageIds) {
            ParkingRecordEntity record = recordById.get(recordId);
            if (record == null) {
                continue;
            }
            WookParkingAuditEntity forceAudit = forceAuditByRecordId.get(recordId);
            items.add(toHistoryItem(record, forceAudit));
        }

        return new ParkingHistoryPageResponse(items, page, size, totalElements, totalPages);
    }

    private static ParkingHistoryItem toHistoryItem(
            ParkingRecordEntity record, WookParkingAuditEntity forceAudit) {
        SeatEntity seat = record.getSeat();

        // 감사 로그의 위치 스냅샷을 우선 사용하고, 없으면 실제 연결된 엔티티에서 읽는다 (없는 값은 null 유지)
        String branchName = firstNonNull(
                forceAudit == null ? null : forceAudit.getBranchName(),
                record.getBranch() == null ? null : record.getBranch().getName());
        String floorName = firstNonNull(
                forceAudit == null ? null : forceAudit.getFloorName(),
                (seat != null && seat.getZone() != null && seat.getZone().getFloor() != null)
                        ? seat.getZone().getFloor().getFloorName()
                        : null);
        String zoneName = firstNonNull(
                forceAudit == null ? null : forceAudit.getZoneName(),
                (seat != null && seat.getZone() != null) ? seat.getZone().getZoneName() : null);
        String seatNo = firstNonNull(
                forceAudit == null ? null : forceAudit.getSeatNo(),
                seat == null ? null : seat.getSeatNo());

        LocalDateTime entryLocal = record.getEntryTime();
        LocalDateTime exitLocal = record.getExitTime();
        LocalDateTime eventLocal = exitLocal != null ? exitLocal : entryLocal;

        Long durationSeconds = exitLocal != null
                ? Math.max(0L, Duration.between(entryLocal, exitLocal).getSeconds())
                : null;

        String exitType;
        if (exitLocal == null) {
            exitType = null;
        } else if (forceAudit != null) {
            exitType = WookParkingAuditEntity.EVENT_ADMIN_FORCE_EXIT;
        } else {
            exitType = "NORMAL";
        }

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
                exitType,
                forceAudit == null ? null : forceAudit.getAdminName(),
                forceAudit == null ? null : forceAudit.getReason(),
                forceAudit == null ? null : toSeoulOffset(forceAudit.getProcessedAt()));
    }

    private static String normalizePlatePattern(String keyword) {
        if (keyword == null) {
            return null;
        }
        String cleaned = keyword.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        return cleaned.isEmpty() ? null : "%" + cleaned + "%";
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }

    private static OffsetDateTime toSeoulOffset(LocalDateTime dt) {
        return dt == null ? null : dt.atZone(WookAdminConfig.SEOUL).toOffsetDateTime();
    }
}
