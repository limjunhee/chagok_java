package com.example.chagok.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import com.example.chagok.admin.model.dto.WookParkingManagementDtos.DetectedSeatItem;

class WookSeatPhotoConfidenceTest {
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void preservesActualZeroAndRejectsMissingOrInvalidScores() throws Exception {
        for (String json : new String[]{"null", "-0.1", "1.1", "\"0.9\"", "true", "{}"}) {
            assertThat(WookSeatPhotoAnalysisClient.confidenceValue(mapper.readTree(json))).isNull();
        }
        assertThat(WookSeatPhotoAnalysisClient.confidenceValue(mapper.readTree("0"))).isZero();
        assertThat(WookSeatPhotoAnalysisClient.confidenceValue(mapper.readTree("0.93"))).isEqualTo(0.93);
        assertThat(WookSeatPhotoAnalysisClient.confidenceValue(mapper.readTree("1"))).isEqualTo(1.0);
    }

    @Test
    void legacyStoredAnalysesRemainReadableWithoutInventedConfidence() throws Exception {
        DetectedSeatItem legacy = mapper.readValue("""
                {"detectedId":"d1","seatNo":"A-01","row":"left",
                 "polygon":[[0,0],[10,0],[10,10]],"occupancyStatus":"UNKNOWN"}
                """, DetectedSeatItem.class);
        assertThat(legacy.confidence()).isNull();
        assertThat(legacy.occupancyStatus()).isEqualTo("UNKNOWN");
    }
}
