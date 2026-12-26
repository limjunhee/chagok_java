package com.example.chagok.admin.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.chagok.admin.model.entity.WookParkingAuditEntity;

public interface WookParkingAuditRepository extends JpaRepository<WookParkingAuditEntity, Long> {

    List<WookParkingAuditEntity> findAllByEventTypeAndRecordIdInOrderByProcessedAtDescAuditIdDesc(
            String eventType, List<Long> recordIds);
}
