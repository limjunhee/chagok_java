package com.example.chagok.admin.repository;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;
import java.util.List;

@Data
public class ParkSeatResponse {

    private String zone;

    @JsonProperty("image_size")
    private ImageSize imageSize;

    @JsonProperty("total_bays")
    private int totalBays;

    @JsonProperty("available_bays")
    private int availableBays;

    private List<ParkingBay> left;
    private List<ParkingBay> right;

    @Data
    public static class ImageSize {
        private int width;
        private int height;
    }

    @Data
    public static class ParkingBay {
        private int id;
        private boolean available;
        private List<List<Integer>> polygon;
    }
}