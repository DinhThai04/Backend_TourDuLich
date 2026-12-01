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
public class VerifyFileResponse {
    private UUID fileId;
    private boolean exists;
    private String ownerType;
    private String ownerId;
    private String url;
    private boolean canDelete;
}
