package com.sgutour.catalog.file.dto.internal;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LockAvatarRequest {
    @NotNull
    private UUID fileId;

    @NotBlank
    private String url;

    @NotBlank
    private String contentType;

    @Positive
    private long size;
}
