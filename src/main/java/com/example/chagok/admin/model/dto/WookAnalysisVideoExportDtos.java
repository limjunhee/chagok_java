package com.example.chagok.admin.model.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public final class WookAnalysisVideoExportDtos {

    private WookAnalysisVideoExportDtos() {
    }

    public record ExportAcceptedResponse(
            @JsonProperty("export_id") String exportId,
            @JsonProperty("status") String status) {
    }

    public record ExportErrorInfo(
            @JsonProperty("code") String code,
            @JsonProperty("message") String message) {
    }

    public record ExportStatusResponse(
            @JsonProperty("export_id") String exportId,
            @JsonProperty("status") String status,
            @JsonProperty("progress") Integer progress,
            @JsonProperty("download_url") String downloadUrl,
            @JsonProperty("error") ExportErrorInfo error) {
    }
}
