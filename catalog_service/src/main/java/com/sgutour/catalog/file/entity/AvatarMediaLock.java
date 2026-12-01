package com.sgutour.catalog.file.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "avatar_media_lock")
public class AvatarMediaLock {
    @Id
    @Column(name = "owner_id", length = 19)
    private String ownerId;

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    @Column(name = "avatar_version", nullable = false, columnDefinition = "BIGINT NOT NULL DEFAULT 0")
    private long avatarVersion;
}
