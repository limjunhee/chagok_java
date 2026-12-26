package com.example.chagok.admin.model.dto;

import java.util.List;
import java.util.UUID;

import com.example.chagok.Parking_record.model.dto.ParkingRecordDto;
import com.example.chagok.notification.model.dto.LocalPushTestTargetsResponse.Installation;
import com.example.chagok.vehicle.model.dto.VehicleDto;

public final class WookMemberPushTestDtos {

    private WookMemberPushTestDtos() {
    }

    public record MemberSearchItem(
            Long memberId,
            String loginId,
            String name,
            long installationCount) {
    }

    public record MemberSummary(
            Long memberId,
            String loginId,
            String name) {
    }

    public record VehicleLocation(
            String branchName,
            String floorName,
            String zoneName,
            String seatNo) {
    }

    public record MemberVehicleContext(
            VehicleDto vehicle,
            ParkingRecordDto record,
            VehicleLocation location) {
    }

    public record MemberPushContextResponse(
            MemberSummary member,
            boolean firebaseEnabled,
            List<Installation> installations,
            List<MemberVehicleContext> vehicles) {
    }

    public record SendMemberPushRequest(
            Long memberId,
            UUID installationId,
            String title,
            String body) {
    }
}
