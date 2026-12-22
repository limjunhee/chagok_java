package com.example.chagok.chatbot.service;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.Parking_record.model.entity.PaymentState;
import com.example.chagok.Parking_record.model.entity.RecordStatus;
import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberGrade;
import com.example.chagok.member.repository.MemberRepository;
import com.example.chagok.parking_seat.model.entity.SeatEntity;
import com.example.chagok.payment.model.dto.FeeDto;
import com.example.chagok.payment.service.PaymentService;
import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.register.model.entity.RegisterStatus;
import com.example.chagok.register.repository.RegisterRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

// 회원 챗봇의 '내 주차 정보' 도구에 넘길 질문한 회원 본인의 정보
// - 회원 등급, 등록 차량 번호, 주차 중인 차량의 위치·입차 시각과 지금 요금을 담습니다.
// - 요금은 앱 정산 화면(/get_myParking)과 같은 PaymentService 계산값이라 결제 내역·출차 유예 시간이 반영됩니다.
// - 전화번호·아이디 등 답변에 필요 없는 개인정보는 넣지 않습니다.
@Service
@RequiredArgsConstructor
public class MemberChatContextService {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Map<RegisterStatus, String> REGISTER_LABEL = Map.of(
            RegisterStatus.APPROVED, "승인",
            RegisterStatus.PENDING, "승인 대기",
            RegisterStatus.REJECTED, "반려");
    private static final Map<PaymentState, String> PAYMENT_LABEL = Map.of(
            PaymentState.UNPAID, "미결제",
            PaymentState.PAID, "결제 완료",
            PaymentState.FREE, "무료");

    private final MemberRepository memberRepository;
    private final RegisterRepository registerRepository;
    private final ParkingRecordRepository parkingRecordRepository;
    private final PaymentService paymentService;
    private final JsonMapper jsonMapper;

    @Transactional(readOnly = true)
    public ObjectNode snapshot(LoginUser loginUser) {
        MemberEntity member = memberRepository.findById(loginUser.id())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "회원 정보를 찾을 수 없습니다."));
        ObjectNode result = jsonMapper.createObjectNode()
                .put("이름", member.getName())
                .put("등급", member.getGrade() == MemberGrade.VIP ? "VIP" : "일반 회원");

        ArrayNode vehicles = result.putArray("차량");
        for (RegisterEntity register : registerRepository.findAllByMember_MemberId(member.getMemberId())) {
            vehicles.addObject()
                    .put("차량번호", register.getVehicle().getPlateNumber())
                    .put("등록상태", REGISTER_LABEL.getOrDefault(register.getStatus(), "승인"));
        }

        // 지금 요금은 정산 화면과 같은 계산을 쓰고, 위치만 주차 기록에서 덧붙인다.
        List<FeeDto> fees = paymentService.getMyParking(loginUser);
        Map<Long, ParkingRecordEntity> records = parkingRecordRepository
                .findAllById(fees.stream().map(FeeDto::getRecordId).toList()).stream()
                .collect(Collectors.toMap(ParkingRecordEntity::getRecordId, Function.identity()));
        ArrayNode parked = result.putArray("주차중");
        for (FeeDto fee : fees) {
            ParkingRecordEntity record = records.get(fee.getRecordId());
            parked.addObject()
                    .put("차량번호", fee.getPlateNumber())
                    .put("지점", record == null ? "" : record.getBranch().getName())
                    .put("위치", location(record == null ? null : record.getSeat()))
                    .put("상태", record != null && record.getStatus() == RecordStatus.PARKED ? "주차 중" : "입차 (주차면 확인 중)")
                    .put("입차시각", format(fee.getEntryTime()))
                    .put("주차시간분", fee.getParkedMinutes())
                    .put("무료시간분", fee.getFreeMinutes())
                    .put("요금부과분", fee.getChargedMinutes())
                    .put("지금낼금액", fee.getAmount())
                    .put("결제상태", PAYMENT_LABEL.getOrDefault(fee.getPaymentState(), "미결제"))
                    .put("계산시각", format(fee.getCalculatedAt()));
        }
        return result;
    }

    private static String location(SeatEntity seat) {
        if (seat == null) return "주차면 확인 중";
        return seat.getZone().getFloor().getFloorName() + "층 " + seat.getZone().getZoneName() + "구역 "
                + seat.getSeatNo() + "번";
    }

    private static String format(LocalDateTime time) {
        return time == null ? "" : time.format(TIME);
    }
}
