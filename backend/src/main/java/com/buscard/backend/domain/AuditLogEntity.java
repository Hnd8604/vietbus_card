package com.buscard.backend.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

/** Append-only record of administrative operations and security events. */
@Entity
@Table(name = "audit_logs", indexes = @Index(name = "ix_audit_time", columnList = "event_time"))
public class AuditLogEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_time", nullable = false)
    private LocalDateTime time;

    @Column(nullable = false, length = 64)
    private String username;

    @Column(nullable = false, length = 20)
    private String role;

    @Column(nullable = false, length = 40)
    private String action;

    @Column(length = 128)
    private String target;

    @Column(columnDefinition = "TEXT")
    private String detail;

    @Column(nullable = false)
    private boolean success;

    protected AuditLogEntity() {
    }

    public AuditLogEntity(LocalDateTime time, String username, String role, String action, String target,
                          String detail, boolean success) {
        this.time = time;
        this.username = username;
        this.role = role;
        this.action = action;
        this.target = target;
        this.detail = detail;
        this.success = success;
    }

    public Long getId() {
        return id;
    }

    public LocalDateTime getTime() {
        return time;
    }

    public String getUsername() {
        return username;
    }

    public String getRole() {
        return role;
    }

    public String getAction() {
        return action;
    }

    public String getTarget() {
        return target;
    }

    public String getDetail() {
        return detail;
    }

    public boolean isSuccess() {
        return success;
    }
}
