package com.example.chagok.chatbot.service;

import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.model.entity.BranchStatus;
import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.parking_seat.model.entity.OccupancyStatus;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// 회원 챗봇의 '실시간 주차 현황' 도구에 넘길 지점·층·구역별 주차면 집계
// - 회원 앱 주차 지도에 공개된 정보(빈자리 수)만 담습니다. 차량 번호·회원 정보는 넣지 않습니다.
// - 사용 중지된 층·구역·주차면은 /get_remainSeats 와 같이 집계에서 제외합니다.
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MemberParkingStatusService {

    private static final Map<BranchStatus, String> STATUS_LABEL = Map.of(
            BranchStatus.OPERATING, "운영 중",
            BranchStatus.PAUSED, "일시 중지",
            BranchStatus.CLOSED, "운영 종료");

    private final BranchRepository branchRepository;
    private final EntityManager entityManager;
    private final JsonMapper jsonMapper;

    // 층·구역별 주차면 수 (지점, 층 이름, 층 순서, 구역 이름, 점유 상태, 개수)
    private record Count(Long branchId, String floor, Integer floorOrder, String zone,
            OccupancyStatus status, long count) {
    }

    // 구역 하나의 집계
    private static final class Tally {
        long total, empty, occupied, unknown;

        void add(OccupancyStatus status, long count) {
            total += count;
            if (status == OccupancyStatus.EMPTY) empty += count;
            else if (status == OccupancyStatus.OCCUPIED) occupied += count;
            else unknown += count;
        }

        void add(Tally other) {
            total += other.total;
            empty += other.empty;
            occupied += other.occupied;
            unknown += other.unknown;
        }

        ObjectNode put(ObjectNode node) {
            return node.put("전체", total).put("빈자리", empty).put("사용중", occupied).put("확인불가", unknown);
        }
    }

    public ArrayNode snapshot() {
        List<Count> counts = entityManager.createQuery("""
                select f.branch.branchId, f.floorName, f.floorOrder, z.zoneName, s.occupancyStatus, count(s)
                from SeatEntity s join s.zone z join z.floor f
                where f.active = true and z.active = true and s.active = true and s.retiredAt is null
                group by f.branch.branchId, f.floorName, f.floorOrder, z.zoneName, s.occupancyStatus
                """, Object[].class).getResultList().stream()
                .map(row -> new Count((Long) row[0], (String) row[1], (Integer) row[2], (String) row[3],
                        (OccupancyStatus) row[4], ((Number) row[5]).longValue()))
                .toList();

        // 지점 → 층 → 구역 순서로 묶는다. (층은 위층부터, 구역은 이름순)
        Map<Long, Map<String, Map<String, Tally>>> grouped = new LinkedHashMap<>();
        counts.stream()
                .sorted(Comparator.comparing(Count::branchId)
                        .thenComparing(Count::floorOrder, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(Count::zone))
                .forEach(c -> grouped.computeIfAbsent(c.branchId(), k -> new LinkedHashMap<>())
                        .computeIfAbsent(c.floor(), k -> new LinkedHashMap<>())
                        .computeIfAbsent(c.zone(), k -> new Tally())
                        .add(c.status(), c.count()));

        ArrayNode result = jsonMapper.createArrayNode();
        for (BranchEntity branch : branchRepository.findAll(Sort.by("branchId"))) {
            boolean operating = branch.getStatus() == BranchStatus.OPERATING;
            ObjectNode node = result.addObject()
                    .put("지점", branch.getName())
                    .put("상태", STATUS_LABEL.getOrDefault(branch.getStatus(), String.valueOf(branch.getStatus())))
                    .put("운영시간", branch.getOpenTime() + "~" + branch.getCloseTime());
            Tally branchTotal = new Tally();
            ArrayNode floors = node.putArray("층별");
            grouped.getOrDefault(branch.getBranchId(), Map.of()).forEach((floorName, zones) -> {
                Tally floorTotal = new Tally();
                ObjectNode floor = floors.addObject().put("층", floorName);
                ArrayNode zoneNodes = floor.putArray("구역별");
                zones.forEach((zoneName, tally) -> {
                    floorTotal.add(tally);
                    tally.put(zoneNodes.addObject().put("구역", zoneName));
                });
                floorTotal.put(floor);
                branchTotal.add(floorTotal);
            });
            branchTotal.put(node);
            // 운영 중이 아닌 지점은 /get_remainSeats 와 같이 이용 가능한 빈자리를 0으로 안내한다.
            node.put("이용가능빈자리", operating ? branchTotal.empty : 0);
        }
        return result;
    }
}
