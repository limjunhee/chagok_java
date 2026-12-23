package com.example.chagok.member.model.dto;

import com.example.chagok.member.model.entity.MemberGrade;
import com.example.chagok.member.model.entity.MemberStatus;

// 관리자가 회원의 등급·상태를 바꿀 때 쓰는 요청 (보낸 값만 수정)
public record MemberStatusRequest(MemberGrade grade, MemberStatus status) {
}
