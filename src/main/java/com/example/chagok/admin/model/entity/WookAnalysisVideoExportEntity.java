package com.example.chagok.admin.model.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Getter
@Setter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Table(name = "wook_analysis_video_export")
public class WookAnalysisVideoExportEntity {

    public static final String TYPE_ENTRY = "entry";
    public static final String TYPE_EXIT = "exit";

    public static final String STATUS_QUEUED = "QUEUED";
    public static final String STATUS_RENDERING = "RENDERING";
    public static final String STATUS_READY = "READY";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_EXPIRED = "EXPIRED";

    @Id
    @Column(name = "export_id", length = 36)
    private String exportId;

    @Column(name = "analysis_type", nullable = false, length = 16)
    private String analysisType;

    @Column(name = "session_id", nullable = false, length = 64)
    private String sessionId;

    @Column(name = "admin_id", nullable = false)
    private Long adminId;

    @Column(name = "branch_id", nullable = false)
    private Long branchId;

    @Column(name = "result_hash", nullable = false, length = 64)
    private String resultHash;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Builder.Default
    @Column(name = "progress", nullable = false)
    private int progress = 0;

    @Column(name = "output_file_path", length = 500)
    private String outputFilePath;

    @Column(name = "output_size_bytes")
    private Long outputSizeBytes;

    @Column(name = "download_filename", length = 120)
    private String downloadFilename;

    @Column(name = "error_code", length = 80)
    private String errorCode;

    @Column(name = "error_message", length = 500)
    private String errorMessage;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @Column(name = "expires_at")
    private LocalDateTime expiresAt;
}
