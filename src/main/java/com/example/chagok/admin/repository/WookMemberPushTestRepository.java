package com.example.chagok.admin.repository;

import java.util.List;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import com.example.chagok.Parking_record.model.entity.ParkingRecordEntity;
import com.example.chagok.member.model.entity.MemberEntity;
import com.example.chagok.member.model.entity.MemberStatus;
import com.example.chagok.notification.model.entity.PushInstallationEntity;
import com.example.chagok.register.model.entity.RegisterEntity;
import com.example.chagok.register.model.entity.RegisterStatus;

public interface WookMemberPushTestRepository extends Repository<MemberEntity, Long> {

    @Query("""
            select m
            from MemberEntity m
            where m.status <> :excludedStatus
            order by m.memberId asc
            """)
    List<MemberEntity> findSelectableMembers(@Param("excludedStatus") MemberStatus excludedStatus);

    @Query("""
            select m
            from MemberEntity m
            where m.status <> :excludedStatus
              and (lower(m.loginId) like :pattern or lower(m.name) like :pattern)
            order by m.memberId asc
            """)
    List<MemberEntity> searchSelectableMembersByPattern(
            @Param("excludedStatus") MemberStatus excludedStatus,
            @Param("pattern") String pattern);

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
            where p.memberId = :memberId
            order by p.updatedAt desc, p.installationId asc
            """)
    List<PushInstallationEntity> findInstallationsByMemberId(@Param("memberId") Long memberId);

    @Query("""
            select r
            from RegisterEntity r
            join fetch r.vehicle v
            left join fetch v.seat
            where r.member.memberId = :memberId
              and r.status = :status
            order by r.registeredAt asc, r.registerId asc
            """)
    List<RegisterEntity> findApprovedRegistersWithVehicle(
            @Param("memberId") Long memberId,
            @Param("status") RegisterStatus status);

    @Query("""
            select r
            from ParkingRecordEntity r
            join fetch r.vehicle v
            join fetch r.branch b
            left join fetch r.seat s
            left join fetch s.zone z
            left join fetch z.floor f
            where v.vehicleId in :vehicleIds
              and r.exitTime is null
            order by r.entryTime desc, r.recordId desc
            """)
    List<ParkingRecordEntity> findOpenRecordsWithLocationByVehicleIds(
            @Param("vehicleIds") List<Long> vehicleIds);
}
