package com.example.chagok.nagagi.repository;

import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.nagagi.entity.NagagiFeeSnapshotEntity;

public interface NagagiFeeSnapshotRepository extends JpaRepository<NagagiFeeSnapshotEntity, Long> {

    Optional<NagagiFeeSnapshotEntity> findByRecordId(Long recordId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from NagagiFeeSnapshotEntity s where s.recordId = :recordId")
    Optional<NagagiFeeSnapshotEntity> findByRecordIdForUpdate(@Param("recordId") Long recordId);
}
