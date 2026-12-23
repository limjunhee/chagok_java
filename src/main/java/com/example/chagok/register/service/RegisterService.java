package com.example.chagok.register.service;

import com.example.chagok.Parking_record.repository.ParkingRecordRepository;
import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.register.model.dto.RegisterApprovalDto;
import com.example.chagok.register.model.dto.RegisterDto;
import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.register.model.entity.RegisterStatus;
import com.example.chagok.register.repository.RegisterRepository;
import com.example.chagok.vehicle.model.dto.VehicleDto;
import com.example.chagok.vehicle.model.entity.VehicleEntity;
import com.example.chagok.vehicle.repository.VehicleRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

// 회원과 차량의 등록 관계를 조회하고 저장합니다.
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RegisterService {

    private final RegisterRepository registerRepository;
    private final VehicleRepository vehicleRepository;
    private final ParkingRecordRepository parkingRecordRepository;
    private final EntityManager entityManager;
    private final AccessChecker accessChecker;

    // 회원 존재 여부를 확인하고 등록 차량 목록을 DTO로 반환합니다.
    public List<VehicleDto> getRegisteredVehicles(LoginUser loginUser, Long memberId) {
        accessChecker.checkOwner(loginUser, memberId);
        findMember(memberId);
        return registerRepository.findAllByMember_MemberId(memberId).stream()
                .map(RegisterEntity::getVehicle)
                .map(VehicleDto::from)
                .toList();
    }

    // 관리자가 회원·차량을 확인한 뒤 기존 차량의 등록 관계를 저장합니다.
    @Transactional
    public RegisterDto createRegister(LoginUser loginUser, Long memberId, Long vehicleId) {
        accessChecker.checkOwner(loginUser, memberId);
        // 신규 회원 차량은 생성 시 자동 연결하며, 기존 차량 연결은 관리자가 확인합니다.
        if (!loginUser.isAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "기존 차량 연결은 관리자 확인이 필요합니다.");
        }
        MemberEntity member = findMember(memberId);
        if (vehicleId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "vehicleId가 필요합니다.");
        }
        VehicleEntity vehicle = vehicleRepository.findById(vehicleId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "차량을 찾을 수 없습니다."));
        if (registerRepository.existsByMember_MemberIdAndVehicle_VehicleId(memberId, vehicleId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "해당 회원에게 이미 등록된 차량입니다.");
        }
        try {
            RegisterEntity register = registerRepository.saveAndFlush(new RegisterEntity(member, vehicle));
            return RegisterDto.from(register);
        } catch (DataIntegrityViolationException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "차량 등록 중복 또는 회원·차량 정보를 확인해 주세요.", exception);
        }
    }

    // 관리자: 차량 등록 신청 목록 (status가 없으면 전체)
    public List<RegisterApprovalDto> getRegisterAll(LoginUser loginUser, RegisterStatus status) {
        accessChecker.findAdmin(loginUser);
        List<RegisterEntity> registers = (status == null)
                ? registerRepository.findAllByOrderByRegisteredAtDesc()
                : registerRepository.findAllByStatusOrderByRegisteredAtDesc(status);
        return registers.stream().map(RegisterApprovalDto::from).toList();
    }

    // 관리자: 승인 대기 개수
    public long countPending(LoginUser loginUser) {
        accessChecker.findAdmin(loginUser);
        return registerRepository.countByStatus(RegisterStatus.PENDING);
    }

    // 관리자: 승인 대기 중인 신청을 승인 또는 반려합니다.
    @Transactional
    public RegisterApprovalDto changeStatus(LoginUser loginUser, Long registerId, RegisterStatus status, String rejectReason) {
        AdminEntity admin = accessChecker.findAdmin(loginUser);
        if (registerId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "registerId가 필요합니다.");
        }
        RegisterEntity register = registerRepository.findById(registerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "등록 신청을 찾을 수 없습니다."));
        if (register.getStatus() != RegisterStatus.PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 처리된 신청입니다.");
        }
        if (status == RegisterStatus.APPROVED) {
            register.approve(admin.getAdminId());
        } else if (status == RegisterStatus.REJECTED) {
            if (rejectReason == null || rejectReason.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "반려 사유를 입력해 주세요.");
            }
            register.reject(admin.getAdminId(), rejectReason.trim());
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status는 APPROVED 또는 REJECTED만 가능합니다.");
        }
        return RegisterApprovalDto.from(register);
    }

    // 관리자: 회원-차량 등록 관계(register 행)만 해제합니다.
    // 차량(vehicle), 주차기록, 결제기록, 회원 정보는 삭제하지 않습니다.
    // 주차 중(출차 전) 차량은 출차 정산 때 회원 등급 무료 시간이 바뀌므로 해제를 막습니다.
    @Transactional
    public void deleteRegister(LoginUser loginUser, Long registerId) {
        accessChecker.findAdmin(loginUser); // 관리자가 아니면 403, 삭제된 관리자면 401
        if (registerId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "registerId가 필요합니다.");
        }
        RegisterEntity register = registerRepository.findById(registerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "차량 등록 정보를 찾을 수 없습니다."));
        VehicleEntity vehicle = register.getVehicle();
        if (vehicle.getSeat() != null
                || !parkingRecordRepository.findOpenRecordsByVehicles(List.of(vehicle.getVehicleId())).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "현재 주차 중인 차량은 등록을 해제할 수 없습니다. 출차 후 다시 시도해 주세요.");
        }
        registerRepository.delete(register);
        registerRepository.flush();
    }

    // 회원 ID의 입력 여부와 회원 존재 여부를 확인합니다.
    private MemberEntity findMember(Long memberId) {
        if (memberId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "memberId가 필요합니다.");
        }
        MemberEntity member = entityManager.find(MemberEntity.class, memberId);
        if (member == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다.");
        }
        return member;
    }
}
