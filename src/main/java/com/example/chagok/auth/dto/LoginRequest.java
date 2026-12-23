package com.example.chagok.auth.dto;

// 로그인 요청 레코드 클래스(불변객체)
// 회원, 관리자 공통
// 예시 -> { "loginId": "user01", "password": "password" }
public record LoginRequest(String loginId, String password) {
    @Override
    public String toString() {
        return "LoginRequest[loginId=" + loginId + ", password=****]";
    }
}

// **참고**
// 1. 매개변수 이름이 곧 JSON 키임 -> React, Flutter와 약속된 이름이니 바꾸면 안됨

// 2. record가 toString을 자동으로 만들어서 LoginRequest[loginId=user01, password=password]처럼 비밀번호가 그대로 나올 수도 있음
//    요청 객체를 통째로 로그에 남기지 않으면 문제 없으나, 확실히 막기 위해 toString을 덮어씀(엔티티의 @ToString.Exclude와 같은 원리)
//    로그에서 비밀번호 잘 찍히는 지 확인하려면 오버라이드 주석처리만 하면 됨
