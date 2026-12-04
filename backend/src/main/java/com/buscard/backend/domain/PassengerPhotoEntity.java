package com.buscard.backend.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Ảnh JPEG của hành khách, lưu ở bảng riêng để các danh sách không bao giờ tải nó. */
@Entity
@Table(name = "passenger_photos")
public class PassengerPhotoEntity {

    @Id
    @Column(name = "passenger_id")
    private Long passengerId;

    @Column(nullable = false, length = 8192)
    private byte[] jpeg;

    protected PassengerPhotoEntity() {
    }

    public PassengerPhotoEntity(Long passengerId, byte[] jpeg) {
        this.passengerId = passengerId;
        this.jpeg = jpeg;
    }

    public byte[] getJpeg() {
        return jpeg;
    }
}
