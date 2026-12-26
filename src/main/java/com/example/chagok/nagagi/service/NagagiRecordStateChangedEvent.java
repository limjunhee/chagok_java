package com.example.chagok.nagagi.service;

public record NagagiRecordStateChangedEvent(
        Long recordId,
        Long branchId,
        String reason) {
}
