package com.example.chagok.notification.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.example.chagok.notification.model.entity.PushInstallationEntity;

public interface PushInstallationRepository extends JpaRepository<PushInstallationEntity, UUID> {

    // 로컬 관리자 선택창용입니다. 무제한 조회를 피하고 최근 등록·갱신된 100대만 제공합니다.
    List<PushInstallationEntity> findTop100ByOrderByUpdatedAtDescInstallationIdAsc();

    @Modifying
    @Query(value = """
            insert into push_installation (installation_id, fid, member_id, platform, updated_at)
            values (:installationId, :fid, :memberId, :platform, clock_timestamp())
            on conflict (installation_id) do update
            set fid = excluded.fid, member_id = excluded.member_id,
                platform = excluded.platform, updated_at = clock_timestamp()
            """, nativeQuery = true)
    void upsert(@Param("installationId") UUID installationId, @Param("fid") String fid,
                @Param("memberId") Long memberId, @Param("platform") String platform);

    Optional<PushInstallationEntity> findByInstallationIdAndMemberId(UUID installationId, Long memberId);

    @Modifying
    @Query("delete from PushInstallationEntity p where p.installationId = :installationId and p.memberId = :memberId")
    void deleteOwned(@Param("installationId") UUID installationId, @Param("memberId") Long memberId);

    @Transactional
    @Modifying
    @Query("""
            delete from PushInstallationEntity p
            where p.installationId = :installationId and p.memberId = :memberId and p.fid = :fid
            """)
    void deleteOwnedWithFid(@Param("installationId") UUID installationId, @Param("memberId") Long memberId,
                            @Param("fid") String fid);

    @Modifying
    @Query("delete from PushInstallationEntity p where p.memberId = :memberId")
    void deleteByMemberId(@Param("memberId") Long memberId);
}
