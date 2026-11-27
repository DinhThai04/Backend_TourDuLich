package com.sgutour.catalog.file.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

@Entity
@Table(name = "tour_media_lock")
public class TourMediaLock {
    @Id
    @Column(name = "tour_id", length = 9)
    private String tourId;

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;
}
