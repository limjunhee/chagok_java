package com.example.chagok.admin.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.Parking_record.model.dto.ParkingRecordDto;
import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.admin.model.dto.WookMemberPushTestDtos.MemberPushContextResponse;
import com.example.chagok.admin.model.dto.WookMemberPushTestDtos.MemberSearchItem;
import com.example.chagok.admin.model.dto.WookMemberPushTestDtos.MemberSummary;
import com.example.chagok.admin.model.dto.WookMemberPushTestDtos.MemberVehicleContext;
import com.example.chagok.admin.model.dto.WookMemberPushTestDtos.SendMemberPushRequest;
import com.example.chagok.admin.model.dto.WookMemberPushTestDtos.VehicleLocation;
import com.example.chagok.admin.repository.WookMemberPushTestRepository;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.notification.model.dto.LocalPushTestTargetsResponse.Installation;
import com.example.chagok.notification.service.MemberPushInstallationService;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.register.model.entity.RegisterStatus;
import com.example.chagok.vehicle.model.dto.VehicleDto;
import com.example.chagok.vehicle.model.entity.VehicleEntity;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class WookMemberPushTestService {

    private static final int MAX_TITLE_LENGTH = 100;
    private static final int MAX_BODY_LENGTH = 500;

    private final AccessChecker accessChecker;
    private final MemberRepository memberRepository;
    private final WookMemberPushTestRepository wookMemberPushTestRepository;
    private final MemberPushInstallationService memberPushInstallationService;

    @Transactional(readOnly = true)
    public List<MemberSearchItem> searchMembers(LoginUser loginUser, String keyword) {
        accessChecker.findAdmin(loginUser);

        String trimmed = keyword == null ? "" : keyword.trim();
        List<MemberEntity> members = trimmed.isEmpty()
                ? wookMemberPushTestRepository.findSelectableMembers(MemberStatus.WITHDRAWN)
                : wookMemberPushTestRepository.searchSelectableMembersByPattern(
                        MemberStatus.WITHDRAWN, "%" + trimmed.toLowerCase(Locale.ROOT) + "%");
        if (members.isEmpty()) {
            return List.of();
        }

        List<Long> memberIds = members.stream()
                .map(MemberEntity::getMemberId)
                .toList();
        Map<Long, Long> counts = new HashMap<>();
        List<Object[]> countRows = wookMemberPushTestRepository.countInstallationsByMemberIds(memberIds);
        if (countRows != null) {
            for (Object[] row : countRows) {
                counts.put((Long) row[0], ((Number) row[1]).longValue());
            }
        }

        return members.stream()
                .map(m -> new MemberSearchItem(
                        m.getMemberId(),
                        m.getLoginId(),
                        m.getName(),
                        counts.getOrDefault(m.getMemberId(), 0L)))
                .toList();
    }

    @Transactional(readOnly = true)
    public MemberPushContextResponse getMemberContext(LoginUser loginUser, Long memberId) {
        accessChecker.findAdmin(loginUser);
        MemberEntity member = requireSelectableMember(memberId);

        List<Installation> installations = wookMemberPushTestRepository.findInstallationsByMemberId(memberId).stream()
                .map(Installation::from)
                .toList();

        List<RegisterEntity> registers = wookMemberPushTestRepository.findApprovedRegistersWithVehicle(
                memberId, RegisterStatus.APPROVED);
        Map<Long, VehicleEntity> vehiclesById = new LinkedHashMap<>();
        for (RegisterEntity reg : registers) {
            VehicleEntity vehicle = reg.getVehicle();
            if (vehicle != null) {
                vehiclesById.putIfAbsent(vehicle.getVehicleId(), vehicle);
            }
        }

        Map<Long, ParkingRecordEntity> latestOpenByVehicleId = new HashMap<>();
        if (!vehiclesById.isEmpty()) {
            List<ParkingRecordEntity> openRecords = wookMemberPushTestRepository
                    .findOpenRecordsWithLocationByVehicleIds(List.copyOf(vehiclesById.keySet()));
            if (openRecords != null) {
                for (ParkingRecordEntity record : openRecords) {
                    if (record.getExitTime() == null && record.getVehicle() != null) {
                        latestOpenByVehicleId.putIfAbsent(record.getVehicle().getVehicleId(), record);
                    }
                }
            }
        }

        List<MemberVehicleContext> vehicleContexts = new ArrayList<>(vehiclesById.size());
        for (VehicleEntity vehicle : vehiclesById.values()) {
            ParkingRecordEntity openRecord = latestOpenByVehicleId.get(vehicle.getVehicleId());
            ParkingRecordDto recordDto = openRecord == null ? null : ParkingRecordDto.entityToDto(openRecord);
            VehicleLocation location = openRecord == null ? null : toLocation(openRecord);
            vehicleContexts.add(new MemberVehicleContext(VehicleDto.from(vehicle), recordDto, location));
        }

        return new MemberPushContextResponse(
                new MemberSummary(member.getMemberId(), member.getLoginId(), member.getName()),
                memberPushInstallationService.isPushEnabled(),
                installations,
                vehicleContexts);
    }

    public void sendToMemberDevice(LoginUser loginUser, SendMemberPushRequest request) {
        accessChecker.findAdmin(loginUser);
        if (request == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "발송 요청 본문이 필요합니다.");
        }
        if (request.memberId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "memberId가 필요합니다.");
        }
        if (request.installationId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "installationId가 필요합니다.");
        }

        String title = validateMessageField(request.title(), "알림 제목", MAX_TITLE_LENGTH);
        String body = validateMessageField(request.body(), "알림 내용", MAX_BODY_LENGTH);

        requireSelectableMember(request.memberId());
        memberPushInstallationService.sendAdminTest(
                request.memberId(), request.installationId(), title, body);
    }

    private MemberEntity requireSelectableMember(Long memberId) {
        if (memberId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "memberId가 필요합니다.");
        }
        MemberEntity member = memberRepository.findById(memberId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다."));
        if (member.getStatus() == MemberStatus.WITHDRAWN) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "탈퇴한 회원은 선택할 수 없습니다.");
        }
        return member;
    }

    private static VehicleLocation toLocation(ParkingRecordEntity record) {
        String branchName = record.getBranch() == null ? null : record.getBranch().getName();
        SeatEntity seat = record.getSeat();
        if (seat == null) {
            return new VehicleLocation(branchName, null, null, null);
        }
        String zoneName = seat.getZone() == null ? null : seat.getZone().getZoneName();
        String floorName = (seat.getZone() == null || seat.getZone().getFloor() == null)
                ? null
                : seat.getZone().getFloor().getFloorName();
        return new VehicleLocation(branchName, floorName, zoneName, seat.getSeatNo());
    }

    private static String validateMessageField(String raw, String label, int maxLength) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + "을(를) 입력해 주세요.");
        }
        String trimmed = raw.trim();
        if (trimmed.length() > maxLength) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, label + "은(는) " + maxLength + "자 이하여야 합니다.");
        }
        return trimmed;
    }
}
