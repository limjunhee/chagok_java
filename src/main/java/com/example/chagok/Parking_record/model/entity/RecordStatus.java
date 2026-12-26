package com.example.chagok.Parking_record.model.entity;

public enum RecordStatus {
    ENTERED, // 입차 (자리 찾는 중)
    PARKED, // 주차 중
    EXITING, // 출차 중 (주차면 이탈)
    EXITED, // 출차
    NEEDS_CHECK // 확인 필요
}
