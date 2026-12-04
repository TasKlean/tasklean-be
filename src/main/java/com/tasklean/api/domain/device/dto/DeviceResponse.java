package com.tasklean.api.domain.device.dto;

import com.tasklean.api.domain.device.Device;
import lombok.*;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DeviceResponse {

    private String uid;
    private String deviceType;
    private String deviceName;
    private String browserInfo;
    private String osVersion;
    private String appVersion;
    private Boolean isActive;
    private LocalDateTime lastUsed;
    private LocalDateTime dateCreated;
    private LocalDateTime dateUpdated;

    public static DeviceResponse from(Device device) {
        return DeviceResponse.builder()
                .uid(device.getUid())
                .deviceType(device.getDeviceType())
                .deviceName(device.getDeviceName())
                .browserInfo(device.getBrowserInfo())
                .osVersion(device.getOsVersion())
                .appVersion(device.getAppVersion())
                .isActive(device.getIsActive())
                .lastUsed(device.getLastUsed())
                .dateCreated(device.getDateCreated())
                .dateUpdated(device.getDateUpdated())
                .build();
    }
}
