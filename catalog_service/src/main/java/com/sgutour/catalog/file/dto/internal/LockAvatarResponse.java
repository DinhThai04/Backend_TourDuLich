package com.sgutour.catalog.file.dto.internal;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LockAvatarResponse {
    private UUID fileId;
    private String avatarOwnerId;
    private String url;
    private Long avatarVersion;
    private boolean locked;
}
