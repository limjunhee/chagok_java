package com.example.chagok.admin.model.dto;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;

public final class WookBulkNoticeDtos {

    private WookBulkNoticeDtos() {
    }

    public record ErrorBody(
            String code,
            String message,
            Object details) {
    }

    public record NoticeMemberItem(
            Long memberId,
            String name,
            String loginId,
            long installationCount) {
    }

    public record NoticeMemberPageResponse(
            List<NoticeMemberItem> items,
            List<NoticeMemberItem> content,
            int page,
            int number,
            int size,
            long totalElements,
            int totalPages,
            boolean first,
            boolean last,
            boolean firebaseEnabled) {
    }

    public record CreateRecipientSetRequest(
            String selectionMode,
            List<Long> memberIds,
            String keyword,
            String deviceRegistration,
            String platform,
            List<Long> excludedMemberIds) {
    }

    public record RecipientSetResponse(
            String recipientSetId,
            int selectedMemberCount,
            int targetDeviceCount,
            int noDeviceMemberCount,
            OffsetDateTime expiresAt) {
    }

    public record CreateSendRequest(
            String requestId,
            String recipientSetId,
            String title,
            String body) {
    }

    public record SendAcceptedResponse(
            String sendId,
            String state) {
    }

    public record DeviceDeliveryResult(
            UUID installationId,
            Platform platform,
            String status,
            String errorCode,
            String errorMessage) {
    }

    public record MemberDeliveryResult(
            Long memberId,
            String name,
            String loginId,
            String summaryStatus,
            List<DeviceDeliveryResult> devices) {
    }

    public record SendStatusResponse(
            String sendId,
            String state,
            int selectedMemberCount,
            int targetDeviceCount,
            int acceptedDeviceCount,
            int failedDeviceCount,
            int skippedDeviceCount,
            int unknownDeviceCount,
            int noDeviceMemberCount,
            List<MemberDeliveryResult> memberResults,
            int page,
            int size,
            long totalElements) {
    }

    public record FrozenMemberSnapshot(
            Long memberId,
            String name,
            String loginId,
            List<FrozenDeviceSnapshot> devices) {
    }

    public record FrozenDeviceSnapshot(
            UUID installationId,
            Platform platform) {
    }
}
