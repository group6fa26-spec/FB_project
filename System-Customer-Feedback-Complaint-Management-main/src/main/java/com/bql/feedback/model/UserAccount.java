package com.bql.feedback.model;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/** Tài khoản đăng nhập riêng biệt, liên kết với Customer hoặc Staff qua ID. */
@Entity
@Table(name = "user_accounts")
public class UserAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 100)
    private String username;

    @Column(nullable = false)
    private String password;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Role role;

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private AccountStatus accountStatus;

    private Long customerId;
    private Long staffId;
    private boolean active;
    private LocalDateTime createdAt;
    private LocalDateTime lastLoginAt;
    private boolean mustChangePassword;
    private boolean deleted;
    private LocalDateTime deletedAt;
    private Boolean lockedByFailedLogin;

    protected UserAccount() {
    }

    public UserAccount(Long id, String username, String password, Role role,
                       Long customerId, Long staffId, boolean active, LocalDateTime createdAt) {
        this.id = id;
        this.username = username;
        this.password = password;
        this.role = role;
        this.customerId = customerId;
        this.staffId = staffId;
        this.active = active;
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }
    public Role getRole() { return role; }
    public void setRole(Role role) { this.role = role; }
    public AccountStatus getAccountStatus() {
        if (accountStatus != null) return accountStatus;
        return active ? AccountStatus.APPROVED : AccountStatus.DISABLED;
    }
    public void setAccountStatus(AccountStatus accountStatus) { this.accountStatus = accountStatus; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getStaffId() { return staffId; }
    public void setStaffId(Long staffId) { this.staffId = staffId; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getLastLoginAt() { return lastLoginAt; }
    public void setLastLoginAt(LocalDateTime lastLoginAt) { this.lastLoginAt = lastLoginAt; }
    public boolean isMustChangePassword() { return mustChangePassword; }
    public void setMustChangePassword(boolean mustChangePassword) { this.mustChangePassword = mustChangePassword; }
    public LocalDateTime getDeletedAt() { return deletedAt; }
    public void setDeletedAt(LocalDateTime deletedAt) { this.deletedAt = deletedAt; }
    public boolean isDeleted() { return deleted || deletedAt != null; }
    public void setDeleted(boolean deleted) { this.deleted = deleted; }
    public boolean isLockedByFailedLogin() { return Boolean.TRUE.equals(lockedByFailedLogin); }
    public void setLockedByFailedLogin(boolean lockedByFailedLogin) { this.lockedByFailedLogin = lockedByFailedLogin; }
}
