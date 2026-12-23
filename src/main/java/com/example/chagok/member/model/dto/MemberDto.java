package com.example.chagok.member.model.dto;

import java.time.LocalDateTime;

import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberGrade;
import com.example.chagok.member.model.entity.MemberStatus;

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
public class MemberDto {
    // PK
    private Long memberId;

    private String loginId;

    @ToString.Exclude // 로그에 평문 비밀번호 안남게 추가
    private String password;

    private String name;
    private String phone;

    private MemberGrade grade;
    private MemberStatus status;

    private LocalDateTime updatedAt;

    public MemberEntity dtoToEntity(){
        return MemberEntity.builder()
                            .memberId(this.memberId)
                            .loginId(this.loginId)
                            .password(this.password) // 엔티티에 암호화한 값으로 전달할 것
                            .name(this.name)
                            .phone(this.phone)
                            .grade(this.grade)
                            .status(this.status)
                            .build();
    }

    public static MemberDto entityToDto(MemberEntity entity){
        return MemberDto.builder()
                        .memberId(entity.getMemberId())
                        .loginId(entity.getLoginId())
                        .name(entity.getName())
                        .phone(entity.getPhone())
                        .grade(entity.getGrade())
                        .status(entity.getStatus())
                        .updatedAt(entity.getUpdatedAt())
                        .build();
    }
}