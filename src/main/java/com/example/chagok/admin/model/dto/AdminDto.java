package com.example.chagok.admin.model.dto;

import java.time.LocalDateTime;

import com.example.chagok.admin.model.entity.AdminEntity;
import com.example.chagok.branch.model.entity.BranchEntity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

@Builder
@Getter @Setter @ToString
@AllArgsConstructor
@NoArgsConstructor
public class AdminDto {
    // PK
    private Long adminId;

    // 담당 지점번호(FK)
    private Long branchId;

    private String name;
    private String loginId;

    @ToString.Exclude // 로그에 평문 비밀번호 안남게 추가
    private String password;

    private LocalDateTime updatedAt;

    public AdminEntity dtoToEntity(BranchEntity branch){
        return AdminEntity.builder()
                            .adminId(this.adminId)
                            .branch(branch)
                            .name(this.name)
                            .loginId(this.loginId)
                            .password(this.password) // 엔티티에 암호화한 값으로 전달할 것
                            .build();
    }

    public static AdminDto entityToDto(AdminEntity entity){
        return AdminDto.builder()
                        .adminId(entity.getAdminId())
                        .branchId(entity.getBranch().getBranchId())
                        .name(entity.getName())
                        .loginId(entity.getLoginId())
                        .updatedAt(entity.getUpdatedAt())
                        .build();
    }
}
