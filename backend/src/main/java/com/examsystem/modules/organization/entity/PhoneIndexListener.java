package com.examsystem.modules.organization.entity;

import com.examsystem.common.protection.FieldCipher;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;

public final class PhoneIndexListener {
    private final FieldCipher cipher;

    public PhoneIndexListener(FieldCipher cipher) {
        this.cipher = cipher;
    }

    @PrePersist
    @PreUpdate
    public void synchronize(Employee employee) {
        employee.updatePhoneIndex(cipher.phoneIndex(employee.getPhone()));
    }
}
