package com.example.chagok.notification.model.dto;

import com.example.chagok.notification.model.entity.PushInstallationEntity.Platform;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

public record PushInstallationRequest(String fid, Platform platform) {
    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public static PushInstallationRequest fromJson(@JsonProperty("fid") String fid,
                                                   @JsonProperty("platform") String platform) {
        return new PushInstallationRequest(fid, platform == null ? null : Platform.valueOf(platform));
    }
}
