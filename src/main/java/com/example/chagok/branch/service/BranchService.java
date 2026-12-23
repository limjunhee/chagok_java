package com.example.chagok.branch.service;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.branch.model.dto.BranchDto;
import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.model.entity.BranchStatus;
import com.example.chagok.branch.repository.BranchRepository;

import lombok.RequiredArgsConstructor;

import com.example.chagok.auth.service.AccessChecker;
import com.example.chagok.config.jwt.LoginUser;

// 지점 등록·조회·수정·삭제 로직
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class BranchService {

    private final AccessChecker accessChecker;
    private final BranchRepository branchRepository;

    // 1. 새 지점 추가
    @Transactional
    public BranchDto createBranch(BranchDto dto) {
        if (isBlank(dto.getBranchCode()) || isBlank(dto.getName())
                || dto.getOpenTime() == null || dto.getCloseTime() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "branchCode, name, openTime, closeTime이 필요합니다.");
        }
        if (branchRepository.existsByBranchCode(dto.getBranchCode())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 사용 중인 지점 코드입니다.");
        }
        dto.setBranchId(null); // 새로 만드는 것이므로 id는 DB가 정함
        if (dto.getStatus() == null) {
            dto.setStatus(BranchStatus.OPERATING); // 기본값: 운영
        }
        return BranchDto.entityToDto(branchRepository.save(dto.dtoToEntity()));
    }

    // 2. 지점 불러오기
    public BranchDto getBranch(Long branchId) {
        return BranchDto.entityToDto(findBranch(branchId));
    }

    // 3. 지점 정보 수정 (보낸 값만 수정)
    @Transactional
    public BranchDto updateBranch(LoginUser loginUser, Long branchId, BranchDto dto) {
        BranchEntity branch = findBranch(branchId);
        accessChecker.checkAdminBranch(loginUser, branchId); // 자신 소속의 지점만 수정할 수 있다.

        if (dto.getBranchCode() != null && !dto.getBranchCode().equals(branch.getBranchCode())) {
            if (branchRepository.existsByBranchCode(dto.getBranchCode())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 사용 중인 지점 코드입니다.");
            }
            branch.setBranchCode(dto.getBranchCode());
        }
        if (dto.getName() != null) branch.setName(dto.getName());
        if (dto.getAddress() != null) branch.setAddress(dto.getAddress());
        if (dto.getOpenTime() != null) branch.setOpenTime(dto.getOpenTime());
        if (dto.getCloseTime() != null) branch.setCloseTime(dto.getCloseTime());
        if (dto.getStatus() != null) branch.setStatus(dto.getStatus());

        return BranchDto.entityToDto(branchRepository.saveAndFlush(branch));
    }

    // 4. 지점 삭제
    @Transactional
    public void deleteBranch(Long branchId) {
        BranchEntity branch = findBranch(branchId);
        try {
            branchRepository.delete(branch);
            branchRepository.flush();
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "이 지점에 연결된 층·관리자·주차기록이 있어 삭제할 수 없습니다.", e);
        }
    }

    // 지점을 찾고, 없으면 404
    private BranchEntity findBranch(Long branchId) {
        if (branchId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "branchId가 필요합니다.");
        }
        return branchRepository.findById(branchId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "지점을 찾을 수 없습니다."));
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
