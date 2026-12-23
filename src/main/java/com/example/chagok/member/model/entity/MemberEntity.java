package com.example.chagok.member.model.entity;

import com.example.chagok.BaseTime;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Getter
@Setter 
@NoArgsConstructor(access = AccessLevel.PROTECTED) // 외부에서 빈 객체를 만들지 못하도록 방지
@AllArgsConstructor(access = AccessLevel.PRIVATE) // 외부에서 이 클래스의 전체 필드 생성자를 직접 만드는 것만 방지(빌더 엔티티를 만드는 건 가능)
@Table(name = "member")
@Builder
public class MemberEntity extends BaseTime {

    @Id
    @Setter(AccessLevel.NONE) // setter로 PK 바뀌는거 방지
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "member_id")
    private Long memberId;

    @Column(name = "login_id", nullable = false, unique = true, length = 50)
    private String loginId;

    @Column(name = "password", nullable = false, length = 255)
    private String password; // BCrypt로 암호화된 값

    @Column(name = "name", nullable = false, length = 30)
    private String name;

    @Column(name = "phone", length = 20)
    private String phone;

    @Enumerated(EnumType.STRING)
    @Column(name = "grade", nullable = false, length = 20)
    private MemberGrade grade;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private MemberStatus status;
    
}