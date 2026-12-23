package com.example.chagok.register.model.dto;

import java.time.LocalDateTime;

import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.register.model.entity.RegisterStatus;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.model.entity.VehicleType;

// 관리자 차량 등록 승인 화면에 보여 줄 정보 (회원 + 차량 + 승인 상태)
public record RegisterApprovalDto(
        Long registerId,
        Long memberId,
        String loginId,
        String memberName,
        String phone,
        Long vehicleId,
        String plateNumber,
        String vehicleSize,
        VehicleType vehicleType,
        RegisterStatus status,
        LocalDateTime registeredAt,
        LocalDateTime processedAt,
        String rejectReason) {

    public static RegisterApprovalDto from(RegisterEntity register) {
        MemberEntity member = register.getMember();
        VehicleEntity vehicle = register.getVehicle();
        return new RegisterApprovalDto(
                register.getRegisterId(),
                member.getMemberId(),
                member.getLoginId(),
                member.getName(),
                member.getPhone(),
                vehicle.getVehicleId(),
                vehicle.getPlateNumber(),
                vehicle.getVehicleSize(),
                vehicle.getVehicleType(),
                register.getStatus(),
                register.getRegisteredAt(),
                register.getProcessedAt(),
                register.getRejectReason());
    }
}
