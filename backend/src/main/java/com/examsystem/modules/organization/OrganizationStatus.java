package com.examsystem.modules.organization;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;

final class OrganizationStatus {
    static final String ACTIVE = "active";
    static final String DISABLED = "disabled";

    private OrganizationStatus() {
    }

    static void validate(String status) {
        if (!ACTIVE.equals(status) && !DISABLED.equals(status)) {
            throw BusinessException.of(ErrorCode.VALIDATION_ERROR, "状态无效", 422);
        }
    }
}
