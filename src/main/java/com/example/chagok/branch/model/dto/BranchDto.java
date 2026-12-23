package com.example.chagok.branch.model.dto;

import java.time.LocalDateTime;
import java.time.LocalTime;

import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.branch.model.entity.BranchStatus;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

@Builder
@ToString 
@Getter 
@Setter
@AllArgsConstructor 
@NoArgsConstructor
public class BranchDto {
    private Long branchId;
    
    private String branchCode;
    private String name;
    private String address;

    private LocalTime openTime;
    private LocalTime closeTime;
    private BranchStatus status;

    private LocalDateTime updatedAt;

    public BranchEntity dtoToEntity(){
        return BranchEntity.builder()
                            .branchId(this.branchId)
                            .branchCode(this.branchCode)
                            .name(this.name)
                            .address(this.address)
                            .openTime(this.openTime)
                            .closeTime(this.closeTime)
                            .status(this.status)
                            .build();
    }
    
    public static BranchDto entityToDto(BranchEntity entity){
        return BranchDto.builder()
                        .branchId(entity.getBranchId())
                        .branchCode(entity.getBranchCode())
                        .name(entity.getName())
                        .address(entity.getAddress())
                        .openTime(entity.getOpenTime())
                        .closeTime(entity.getCloseTime())
                        .status(entity.getStatus())
                        .updatedAt(entity.getUpdatedAt())
                        .build();
    }
}
