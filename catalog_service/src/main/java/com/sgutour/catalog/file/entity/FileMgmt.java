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

@Setter
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "file_mgmt", uniqueConstraints = {
        @UniqueConstraint(name = "ux_file_avatar_owner", columnNames = "avatar_owner_id"),
        @UniqueConstraint(name = "ux_file_location", columnNames = "location_id")
})
@FieldDefaults(level = AccessLevel.PRIVATE)
public class FileMgmt {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id")
    String id;

    @Column(name = "owner_id", nullable = false)
    String ownerId;

    @Column(name = "avatar_owner_id", length = 19)
    String avatarOwnerId;

    @Column(name = "tour_id", nullable = false)
    String tourId;

    @Column(name = "location_id")
    Integer locationId;

    @Column(name = "content_type")
    String contentType;

    @Column(name = "size")
    long size;

    @Column(name = "md5_checksum")
    String md5Checksum;

    @Column(name = "path")
    String path;

    @Column(name = "url")
    String url;
}
