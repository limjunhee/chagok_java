package com.example.chagok.admin.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.chagok.admin.model.entity.WookAnalysisResultV2Entity;

public interface WookAnalysisResultV2Repository extends JpaRepository<WookAnalysisResultV2Entity, Long> {

    Optional<WookAnalysisResultV2Entity> findBySessionIdAndAnalysisVehicleId(
            String sessionId, String analysisVehicleId);

    List<WookAnalysisResultV2Entity> findAllBySessionIdOrderByEntryOrderAscAnalysisRecordIdAsc(String sessionId);
}
