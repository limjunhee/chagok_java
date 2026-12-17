package com.example.chagok.chatbot.service;

import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.branch.model.dto.BranchDto;
import com.example.chagok.branch.service.BranchService;
import com.example.chagok.chatbot.model.dto.ChatbotActionParams;
import com.example.chagok.chatbot.service.ChatbotService.PendingAction;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.dto.MemberDto;
import com.example.chagok.member.model.dto.MemberStatusRequest;
import com.example.chagok.member.model.entity.MemberGrade;
import com.example.chagok.member.service.MemberService;
import com.example.chagok.parking_seat.model.entity.SeatType;
import com.example.chagok.parking_seat.service.SeatService;
import com.example.chagok.parking_zone.model.entity.ZoneEntity;
import com.example.chagok.parking_zone.repository.ZoneRepository;
import com.example.chagok.parking_zone.repository.dto.ZoneDto;
import com.example.chagok.parking_zone.service.ZoneService;
import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.register.repository.RegisterRepository;
import com.example.chagok.register.service.RegisterService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

// 관리자가 확인 카드에서 [확인]을 눌렀을 때 실제 변경을 실행합니다.
// - 모든 변경은 기존 서비스(ZoneService, SeatService, MemberService, BranchService, RegisterService)를 그대로 호출하므로
//   기존 권한 검사(AccessChecker: 관리자 여부, 담당 지점)와 검증 로직을 모두 거칩니다.
// - 카드가 만들어진 뒤 데이터가 바뀌었으면(변경 전 값 불일치) 실행하지 않습니다.
// - 한 작업 안의 여러 변경(구역 + 주차면 여러 개)은 하나의 트랜잭션으로 처리합니다.
@Service
@RequiredArgsConstructor
public class ChatbotActionService {

    private final ChatbotService chatbotService;
    private final AccessChecker accessChecker;
    private final ZoneService zoneService;
    private final ZoneRepository zoneRepository;
    private final SeatService seatService;
    private final MemberService memberService;
    private final BranchService branchService;
    private final RegisterService registerService;
    private final RegisterRepository registerRepository;

    // 실행 결과 (message는 채팅창 완료 문구, refresh는 다시 불러올 화면 종류)
    public record ActionResult(String type, String message, String refresh) {
    }

    @Transactional
    public ActionResult execute(LoginUser loginUser, PendingAction action) {
        return switch (action.type()) {
            case ChatbotService.CREATE_ZONE -> createZone(loginUser,
                    chatbotService.params(action, ChatbotActionParams.CreateZone.class));
            case ChatbotService.UPDATE_MEMBER_GRADE -> changeMemberGrade(loginUser,
                    chatbotService.params(action, ChatbotActionParams.MemberGradeChange.class));
            case ChatbotService.UPDATE_BRANCH_HOURS -> changeBranchHours(loginUser,
                    chatbotService.params(action, ChatbotActionParams.BranchHours.class));
            case ChatbotService.DEACTIVATE_ZONE -> deactivateZone(loginUser,
                    chatbotService.params(action, ChatbotActionParams.ZoneDeactivate.class));
            case ChatbotService.DELETE_REGISTER -> deleteRegister(loginUser,
                    chatbotService.params(action, ChatbotActionParams.RegisterDelete.class));
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "지원하지 않는 작업입니다.");
        };
    }

    // [CREATE] 구역 생성 (기존 /post_zone 로직) + 인식된 주차면 생성 (기존 /post_seats 로직)
    private ActionResult createZone(LoginUser loginUser, ChatbotActionParams.CreateZone p) {
        ZoneDto zone = zoneService.createZone(loginUser, p.floorId(), p.zoneName(), blankToNull(p.description()));
        List<String> seatNos = p.seatNos() == null ? List.of() : List.copyOf(new LinkedHashSet<>(p.seatNos()));
        for (String seatNo : seatNos) {
            seatService.createSeat(loginUser, zone.getZoneId(), seatNo, SeatType.NORMAL);
        }
        String seats = seatNos.isEmpty() ? "" : " (주차면 " + seatNos.size() + "개 등록)";
        return new ActionResult(ChatbotService.CREATE_ZONE,
                p.floorName() + "층에 " + zone.getZoneName() + " 구역을 생성했습니다." + seats, "parking");
    }

    // [UPDATE] 회원 등급 변경 (기존 /patch_memberStatus 로직)
    private ActionResult changeMemberGrade(LoginUser loginUser, ChatbotActionParams.MemberGradeChange p) {
        if (p.memberId() == null || p.afterGrade() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "회원과 변경할 등급이 필요합니다.");
        }
        MemberDto member = memberService.getMember(loginUser, p.memberId());
        if (member.getGrade() == p.afterGrade()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 " + gradeLabel(p.afterGrade()) + " 등급인 회원입니다.");
        }
        if (member.getGrade() != p.beforeGrade()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "확인 카드 생성 후 회원 등급이 변경되었습니다. 다시 요청해 주세요.");
        }
        MemberDto updated = memberService.updateGradeStatus(loginUser, p.memberId(),
                new MemberStatusRequest(p.afterGrade(), null));
        return new ActionResult(ChatbotService.UPDATE_MEMBER_GRADE,
                updated.getName() + "(" + updated.getLoginId() + ") 회원의 등급을 " + gradeLabel(p.beforeGrade()) + " → "
                        + gradeLabel(updated.getGrade()) + " 등급으로 변경했습니다.",
                "members");
    }

    // [UPDATE] 지점 운영 시간 변경 (기존 /patch_branch 로직, 담당 지점만)
    private ActionResult changeBranchHours(LoginUser loginUser, ChatbotActionParams.BranchHours p) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        if (!admin.getBranch().getBranchId().equals(p.branchId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "담당 지점의 운영 시간만 변경할 수 있습니다.");
        }
        if (p.openTime() == null && p.closeTime() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "변경할 운영 시간이 필요합니다.");
        }
        BranchDto current = branchService.getBranch(p.branchId());
        if (!Objects.equals(current.getOpenTime(), p.beforeOpenTime())
                || !Objects.equals(current.getCloseTime(), p.beforeCloseTime())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "확인 카드 생성 후 운영 시간이 변경되었습니다. 다시 요청해 주세요.");
        }
        LocalTime open = p.openTime() != null ? p.openTime() : current.getOpenTime();
        LocalTime close = p.closeTime() != null ? p.closeTime() : current.getCloseTime();
        if (!open.isBefore(close)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "운영 시작 시간은 종료 시간보다 빨라야 합니다.");
        }
        if (open.equals(current.getOpenTime()) && close.equals(current.getCloseTime())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 같은 운영 시간입니다.");
        }
        BranchDto changes = new BranchDto(); // 보낸 값만 수정 (나머지 필드 유지)
        changes.setOpenTime(p.openTime());
        changes.setCloseTime(p.closeTime());
        BranchDto updated = branchService.updateBranch(loginUser, p.branchId(), changes);
        return new ActionResult(ChatbotService.UPDATE_BRANCH_HOURS,
                updated.getName() + " 운영 시간을 " + current.getOpenTime() + "~" + current.getCloseTime() + " → "
                        + updated.getOpenTime() + "~" + updated.getCloseTime() + "(으)로 변경했습니다.",
                "branch");
    }

    // [UPDATE] 구역 비활성화 (기존 /active_zone 로직, 데이터 삭제 없음)
    private ActionResult deactivateZone(LoginUser loginUser, ChatbotActionParams.ZoneDeactivate p) {
        if (p.zoneId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "zoneId가 필요합니다.");
        }
        ZoneEntity zone = zoneRepository.findById(p.zoneId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "구역을 찾을 수 없습니다."));
        accessChecker.checkAdminBranch(loginUser, zone.getFloor().getBranch().getBranchId());
        if (!zone.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 비활성화된 구역입니다.");
        }
        zoneService.changeActive(loginUser, p.zoneId(), false);
        return new ActionResult(ChatbotService.DEACTIVATE_ZONE,
                zone.getFloor().getFloorName() + "층 " + zone.getZoneName() + " 구역을 비활성화했습니다.", "parking");
    }

    // [DELETE] 회원-차량 등록 해제 (신규 /delete_register 로직, 차량·기록은 유지)
    private ActionResult deleteRegister(LoginUser loginUser, ChatbotActionParams.RegisterDelete p) {
        if (p.registerId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "registerId가 필요합니다.");
        }
        RegisterEntity register = registerRepository.findById(p.registerId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "이미 해제되었거나 존재하지 않는 등록 정보입니다."));
        if (!register.getVehicle().getVehicleId().equals(p.vehicleId())
                || !register.getMember().getMemberId().equals(p.memberId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "확인 카드 생성 후 등록 정보가 변경되었습니다. 다시 요청해 주세요.");
        }
        registerService.deleteRegister(loginUser, p.registerId());
        return new ActionResult(ChatbotService.DELETE_REGISTER,
                p.plateNumber() + " 차량의 회원 등록을 해제했습니다. (차량·입출차·결제 기록은 유지)", "vehicles");
    }

    private String gradeLabel(MemberGrade grade) {
        return grade == MemberGrade.VIP ? "VIP" : "일반";
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
