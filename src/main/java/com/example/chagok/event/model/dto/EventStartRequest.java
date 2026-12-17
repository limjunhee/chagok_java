package com.example.chagok.event.model.dto;

// body를 생략하면 설정 파일의 기본 이름·수량을 사용합니다.
public record EventStartRequest(String name, Integer totalQuantity) {
}
