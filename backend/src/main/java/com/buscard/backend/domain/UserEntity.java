package com.buscard.backend.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Tài khoản đăng nhập: nhân viên (ADMIN, KIOSK, TERMINAL) hoặc hành khách (PASSENGER, gắn với một hành khách).
 * Các cột thêm sau bản đầu đều có giá trị mặc định để CSDL cũ nâng cấp được.
 */
@Entity
@Table(name = "app_users")
public class UserEntity {

    @Id
    @Column(length = 64)
    private String username;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private Role role;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "full_name", length = 100)
    private String fullName;

    /** Tài khoản bị vô hiệu hóa không đăng nhập được; không xóa hẳn vì nhật ký vẫn tham chiếu tên đăng nhập. */
    @ColumnDefault("true")
    @Column(nullable = false)
    private boolean enabled = true;

    /** Mật khẩu do người khác đặt (tạo mới, đặt lại): phải đổi trước khi dùng được API nào khác. */
    @ColumnDefault("false")
    @Column(name = "must_change_password", nullable = false)
    private boolean mustChangePassword;

    /** Chỉ với TERMINAL: tuyến máy quẹt được gán; null là mọi tuyến. */
    @Column(name = "route_id")
    private Integer routeId;

    /** Chỉ với PASSENGER: hành khách sở hữu tài khoản. */
    @Column(name = "passenger_id", unique = true)
    private Long passengerId;

    @Column(name = "updated_at")
    private Instant updatedAt;

    protected UserEntity() {
    }

    public UserEntity(String username, String passwordHash, Role role, Instant createdAt) {
        this.username = username;
        this.passwordHash = passwordHash;
        this.role = role;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
    }

    public String getUsername() {
        return username;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public Role getRole() {
        return role;
    }

    public void setRole(Role role) {
        this.role = role;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getFullName() {
        return fullName;
    }

    public void setFullName(String fullName) {
        this.fullName = fullName;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isMustChangePassword() {
        return mustChangePassword;
    }

    public void setMustChangePassword(boolean mustChangePassword) {
        this.mustChangePassword = mustChangePassword;
    }

    public Integer getRouteId() {
        return routeId;
    }

    public void setRouteId(Integer routeId) {
        this.routeId = routeId;
    }

    public Long getPassengerId() {
        return passengerId;
    }

    public void setPassengerId(Long passengerId) {
        this.passengerId = passengerId;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
