package com.example.chagok.member.model.dto;

// 회원가입 요청 (등급·상태는 받지 않는다 -> 서버가 NORMAL, ACTIVE로 정함)
public record MemberSignupRequest(String loginId, String password, String name, String phone) {
    // 로그에 회원 정보 찍음(단, 비밀번호 제외)
    @Override
    public String toString() {
        return "MemberSignupRequest[loginId=" + loginId + ", password=****, name=" + name + ", phone=" + phone + "]";

        // 비밀번호를 찍고 싶은 경우
        // return "MemberSignupRequest[loginId=" + loginId + ", password="+ password + ", name=" + name + ", phone=" + phone + "]";
    }
}
