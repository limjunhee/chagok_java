package com.example.chagok.admin.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chagok.admin.model.entity.WookNoticeSendJobEntity;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;

public interface WookBulkNoticeRepository extends JpaRepository<WookNoticeSendJobEntity, String> {

    Optional<WookNoticeSendJobEntity> findByAdminIdAndRequestId(Long adminId, String requestId);

    List<WookNoticeSendJobEntity> findByStateInOrderByCreatedAtAsc(List<String> states);

    @Query("""
            select m
            from MemberEntity m
            where m.status <> :excludedStatus
            order by m.memberId asc
            """)
    Page<MemberEntity> findSelectableMembersPage(
            @Param("excludedStatus") MemberStatus excludedStatus,
            Pageable pageable);

    @Query("""
            select m
            from MemberEntity m
            where m.status <> :excludedStatus
              and (lower(m.loginId) like :pattern or lower(m.name) like :pattern)
            order by m.memberId asc
            """)
    Page<MemberEntity> searchSelectableMembersPage(
            @Param("excludedStatus") MemberStatus excludedStatus,
            @Param("pattern") String pattern,
            Pageable pageable);

    @Query("""
            select m
            from MemberEntity m
            where m.status <> :excludedStatus
            order by m.memberId asc
            """)
    List<MemberEntity> findAllSelectableMembers(@Param("excludedStatus") MemberStatus excludedStatus);

    @Query("""
            select m
            from MemberEntity m
            where m.status <> :excludedStatus
              and (lower(m.loginId) like :pattern or lower(m.name) like :pattern)
            order by m.memberId asc
            """)
    List<MemberEntity> searchAllSelectableMembers(
            @Param("excludedStatus") MemberStatus excludedStatus,
            @Param("pattern") String pattern);

    @Query(value = """
            select m
            from MemberEntity m
            where m.status <> :excludedStatus
              and (:hasKeyword = false or lower(m.loginId) like :pattern or lower(m.name) like :pattern)
              and (
                (:deviceRegistration = 'ALL' and :filterByPlatform = false)
                or (:deviceRegistration = 'UNREGISTERED' and not exists (
                    select 1 from PushInstallationEntity p where p.memberId = m.memberId
                ))
                or ((:deviceRegistration = 'REGISTERED' or :filterByPlatform = true) and exists (
                    select 1 from PushInstallationEntity p
                    where p.memberId = m.memberId
                      and (:filterByPlatform = false or p.platform = :platform)
                ))
              )
            order by m.memberId asc
            """,
            countQuery = """
            select count(m)
            from MemberEntity m
            where m.status <> :excludedStatus
              and (:hasKeyword = false or lower(m.loginId) like :pattern or lower(m.name) like :pattern)
              and (
                (:deviceRegistration = 'ALL' and :filterByPlatform = false)
                or (:deviceRegistration = 'UNREGISTERED' and not exists (
                    select 1 from PushInstallationEntity p where p.memberId = m.memberId
                ))
                or ((:deviceRegistration = 'REGISTERED' or :filterByPlatform = true) and exists (
                    select 1 from PushInstallationEntity p
                    where p.memberId = m.memberId
                      and (:filterByPlatform = false or p.platform = :platform)
                ))
              )
            """)
    Page<MemberEntity> findFilteredSelectableMembersPage(
            @Param("excludedStatus") MemberStatus excludedStatus,
            @Param("hasKeyword") boolean hasKeyword,
            @Param("pattern") String pattern,
            @Param("deviceRegistration") String deviceRegistration,
            @Param("filterByPlatform") boolean filterByPlatform,
            @Param("platform") Platform platform,
            Pageable pageable);

    @Query("""
            select m
            from MemberEntity m
            where m.status <> :excludedStatus
              and (:hasKeyword = false or lower(m.loginId) like :pattern or lower(m.name) like :pattern)
              and (
                (:deviceRegistration = 'ALL' and :filterByPlatform = false)
                or (:deviceRegistration = 'UNREGISTERED' and not exists (
                    select 1 from PushInstallationEntity p where p.memberId = m.memberId
                ))
                or ((:deviceRegistration = 'REGISTERED' or :filterByPlatform = true) and exists (
                    select 1 from PushInstallationEntity p
                    where p.memberId = m.memberId
                      and (:filterByPlatform = false or p.platform = :platform)
                ))
              )
            order by m.memberId asc
            """)
    List<MemberEntity> findAllFilteredSelectableMembers(
            @Param("excludedStatus") MemberStatus excludedStatus,
            @Param("hasKeyword") boolean hasKeyword,
            @Param("pattern") String pattern,
            @Param("deviceRegistration") String deviceRegistration,
            @Param("filterByPlatform") boolean filterByPlatform,
            @Param("platform") Platform platform);

    @Query("""
            select m
            from MemberEntity m
            where m.memberId in :memberIds
            order by m.memberId asc
            """)
    List<MemberEntity> findMembersByIds(@Param("memberIds") List<Long> memberIds);

    @Query("""
            select p.memberId, count(p)
            from PushInstallationEntity p
            where p.memberId in :memberIds
            group by p.memberId
            """)
    List<Object[]> countInstallationsByMemberIds(@Param("memberIds") List<Long> memberIds);

    @Query("""
            select p
            from PushInstallationEntity p
            where p.memberId in :memberIds
            order by p.memberId asc, p.updatedAt desc, p.installationId asc
            """)
    List<PushInstallationEntity> findAllInstallationsByMemberIds(@Param("memberIds") List<Long> memberIds);
}
