package com.sgutour.catalog.file.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.FieldDefaults;

import java.time.LocalDateTime;

@Entity
@Table(name = "file_reference", uniqueConstraints = {
        @UniqueConstraint(name = "uk_file_owner", columnNames = {"file_id", "owner_type", "owner_id"})
})
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
public class FileReference {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    Long id;

    @Column(name = "file_id", nullable = false, length = 36)
    String fileId;

    @Column(name = "owner_type", nullable = false, length = 20)
    String ownerType;

    @Column(name = "owner_id", nullable = false, length = 80)
    String ownerId;

    @Column(name = "created_at", nullable = false)
    LocalDateTime createdAt;
}
