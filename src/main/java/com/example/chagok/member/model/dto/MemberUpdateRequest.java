package com.example.chagok.member.model.dto;

// 회원 본인 정보 수정 요청 (보낸 값만 수정, 등급 및 상태는 받지 않는다.)
public record MemberUpdateRequest(String loginId, String password, String name, String phone) {
    @Override
    public String toString() {
        return "MemberUpdateRequest[loginId=" + loginId + ", password=****, name=" + name + ", phone=" + phone + "]";

        // 로그에 비밀번호 찍고 싶은 경우
        // return "MemberUpdateRequest[loginId=" + loginId + ", password="+ password + ", name=" + name + ", phone=" + phone + "]";
    }
}
