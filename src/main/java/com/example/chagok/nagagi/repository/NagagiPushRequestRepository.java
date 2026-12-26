package com.example.chagok.nagagi.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.chagok.nagagi.entity.NagagiPushRequestEntity;

public interface NagagiPushRequestRepository extends JpaRepository<NagagiPushRequestEntity, Long> {

    Optional<NagagiPushRequestEntity> findByRecordIdAndSnapshotId(Long recordId, Long snapshotId);

    Optional<NagagiPushRequestEntity> findFirstByRecordIdOrderByPushRequestIdDesc(Long recordId);

    List<NagagiPushRequestEntity> findByStatusIn(List<String> statuses);
}
