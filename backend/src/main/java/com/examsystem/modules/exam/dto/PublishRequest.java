package com.examsystem.modules.exam.dto;

public record PublishRequest(String previewToken, boolean reuseConfirmed, String reuseReason) {
}
