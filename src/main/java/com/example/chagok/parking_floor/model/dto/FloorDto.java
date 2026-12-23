package com.example.chagok.parking_floor.model.dto;

import java.time.LocalDateTime;

import com.example.chagok.branch.model.entity.BranchEntity;
import com.example.chagok.parking_floor.model.entity.FloorEntity;
import com.example.chagok.parking_floor.model.entity.FloorType;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

@Getter 
@Setter 
@AllArgsConstructor 
@NoArgsConstructor
@Builder 
@ToString 
public class FloorDto {
    // PK
    private Long floorId;

    // 지점번호(FK)
    private Long branchId;

    private String floorName;
    private Integer floorOrder;
    private FloorType floorType;

    private Boolean active; // 요청 JSON에 active가 없어도 400이 나지 않도록 Boolean 사용
    private String description;

    private LocalDateTime updatedAt;

    // 층 생성 전용 (수정은 findById로 불러온 엔티티에 setter 사용)
    // 수정할 때 이 메서드 써야 할 상황 온다면 회의 후 변경해야 함
    public FloorEntity dtoToEntity(BranchEntity branch){
        return FloorEntity.builder()
                            .floorId(this.floorId)
                            .branch(branch)
                            .floorName(this.floorName)
                            .floorOrder(this.floorOrder)
                            .floorType(this.floorType)
                            .active(true) // 층을 처음 만들 때 이용 가능한 층으로 (기본값)
                            .description(this.description)
                            .build();
    }

    public static FloorDto entityToDto(FloorEntity entity) {
        return FloorDto.builder()
                        .floorId(entity.getFloorId())
                        .branchId(entity.getBranch().getBranchId())
                        .floorName(entity.getFloorName())
                        .floorOrder(entity.getFloorOrder())
                        .floorType(entity.getFloorType())
                        .active(entity.isActive())
                        .description(entity.getDescription())
                        .updatedAt(entity.getUpdatedAt())
                        .build();
    }
}
