package com.buscard.backend.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Các giá trị nhỏ được lưu bền phía server. */
@Entity
@Table(name = "system_settings")
public class SystemSettingEntity {

    @Id
    @Column(length = 64)
    private String name;

    @Column(name = "setting_value", nullable = false, length = 255)
    private String value;

    protected SystemSettingEntity() {
    }

    public SystemSettingEntity(String name, String value) {
        this.name = name;
        this.value = value;
    }

    public String getValue() {
        return value;
    }
}
