package com.examsystem.modules.organization.entity;

import com.examsystem.common.IdGenerator;
import com.examsystem.common.LogSanitizer;
import com.examsystem.common.protection.ProtectedColumn;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "employees")
@EntityListeners(PhoneIndexListener.class)
public class Employee {

    @Id
    private String id;

    @Column(name = "employee_no", nullable = false, unique = true, length = 50)
    private String employeeNo;

    @Column(name = "display_name", nullable = false, length = 100)
    private String displayName;

    @Column(name = "department_id", nullable = false, length = 32)
    private String departmentId;

    @Column(length = 255)
    @Convert(converter = ProtectedColumn.Phone.class)
    private String phone;

    @Column(name = "phone_lookup", length = 64, unique = true)
    private String phoneLookup;

    void updatePhoneIndex(String index) {
        this.phoneLookup = index;
    }

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Column(nullable = false, length = 20)
    private String status = "active";

    @Column(name = "is_admin", nullable = false)
    private boolean admin;

    @Column(name = "has_outage_disposition", nullable = false)
    private boolean hasOutageDisposition;

    @Column(name = "must_change_password", nullable = false)
    private boolean mustChangePassword = true;

    @Column(name = "mini_program_open_id", unique = true, length = 64)
    private String miniProgramOpenId;

    @Column(name = "wechat_revision", nullable = false)
    private long wechatRevision;

    @Column(name = "failed_login_count", nullable = false)
    private int failedLoginCount;

    @Column(name = "failed_login_times")
    private String failedLoginTimes;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static Employee onboard(
            String employeeNo, String displayName, String departmentId, String phone, String passwordHash
    ) {
        Employee employee = new Employee();
        employee.id = IdGenerator.newId("emp");
        employee.employeeNo = employeeNo;
        employee.displayName = displayName;
        employee.departmentId = departmentId;
        employee.phone = phone;
        employee.passwordHash = passwordHash;
        return employee;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getEmployeeNo() {
        return employeeNo;
    }

    public void setEmployeeNo(String employeeNo) {
        this.employeeNo = employeeNo;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getDepartmentId() {
        return departmentId;
    }

    public void setDepartmentId(String departmentId) {
        this.departmentId = departmentId;
    }

    public String getPhone() {
        return phone;
    }

    public String maskedPhone() {
        return phone == null || phone.length() < 7 ? null : LogSanitizer.maskPhone(phone);
    }

    public boolean hasWechatBinding() {
        return miniProgramOpenId != null && !miniProgramOpenId.isBlank();
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        if ("active".equals(this.status) && !"active".equals(status)) {
            wechatRevision++;
        }
        this.status = status;
    }

    public boolean isAdmin() {
        return admin;
    }

    public void setAdmin(boolean admin) {
        this.admin = admin;
    }

    public boolean isHasOutageDisposition() {
        return hasOutageDisposition;
    }

    public void setHasOutageDisposition(boolean hasOutageDisposition) {
        this.hasOutageDisposition = hasOutageDisposition;
    }

    public boolean isMustChangePassword() {
        return mustChangePassword;
    }

    public void setMustChangePassword(boolean mustChangePassword) {
        this.mustChangePassword = mustChangePassword;
    }

    public long getWechatRevision() {
        return wechatRevision;
    }

    public String getMiniProgramOpenId() {
        return miniProgramOpenId;
    }

    public void setMiniProgramOpenId(String miniProgramOpenId) {
        if (!Objects.equals(this.miniProgramOpenId, miniProgramOpenId)) {
            wechatRevision++;
        }
        this.miniProgramOpenId = miniProgramOpenId;
    }

    public int getFailedLoginCount() {
        return failedLoginCount;
    }

    public void setFailedLoginCount(int failedLoginCount) {
        this.failedLoginCount = failedLoginCount;
    }

    public void clearLoginFailures() {
        failedLoginCount = 0;
        failedLoginTimes = null;
        lockedUntil = null;
    }

    public void registerLoginFailure(Instant now, int threshold, int lockMinutes) {
        if (lockedUntil != null && !lockedUntil.isAfter(now)) {
            clearLoginFailures();
        }
        long cutoff = now.minusSeconds(15 * 60).toEpochMilli();
        var times = new java.util.StringJoiner(",");
        if (failedLoginTimes != null) {
            for (String value : failedLoginTimes.split(",")) {
                if (Long.parseLong(value) > cutoff) {
                    times.add(value);
                }
            }
        }
        failedLoginTimes = times.add(Long.toString(now.toEpochMilli())).toString();
        failedLoginCount = failedLoginTimes.split(",").length;
        if (failedLoginCount >= threshold) {
            lockedUntil = now.plusSeconds(lockMinutes * 60L);
        }
    }

    public Instant getLockedUntil() {
        return lockedUntil;
    }

    public void setLockedUntil(Instant lockedUntil) {
        this.lockedUntil = lockedUntil;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
