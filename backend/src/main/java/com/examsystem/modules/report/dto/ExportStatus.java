package com.examsystem.modules.report.dto;

import java.time.Instant;

public record ExportStatus(String jobId, String status, String downloadUrl, Instant expiresAt) {
}
