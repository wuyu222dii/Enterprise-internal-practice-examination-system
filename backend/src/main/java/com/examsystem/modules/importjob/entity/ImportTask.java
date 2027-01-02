package com.examsystem.modules.importjob.entity;

import com.examsystem.common.JsonColumn;
import com.examsystem.common.protection.ProtectedColumn;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;

@Entity
@Table(name = "import_tasks")
public class ImportTask {

    @Id
    private String id;

    @Column(name = "question_bank_id", nullable = false, length = 32)
    private String questionBankId;

    @Column(nullable = false, length = 30)
    private String status;

    @Column(name = "file_key", length = 500)
    private String fileKey;

    @Convert(converter = ProtectedColumn.ConfirmToken.class)
    @Column(name = "confirm_token", length = 255)
    private String confirmToken;

    @Column(name = "importable_count", nullable = false)
    private int importableCount;

    @Column(name = "error_count", nullable = false)
    private int errorCount;

    @Convert(converter = ProtectedColumn.Preview.class)
    @JsonColumn
    @Column(name = "preview_json")
    private String previewJson;

    @Column(name = "created_by", nullable = false, length = 32)
    private String createdBy;

    @Column(name = "last_activity_at", nullable = false)
    private Instant lastActivityAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "template_version", length = 24)
    private String templateVersion;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public Instant getLastActivityAt() { return lastActivityAt; }
    public void setLastActivityAt(Instant value) { this.lastActivityAt = value; }
    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant value) { this.completedAt = value; }
    public String getTemplateVersion() { return templateVersion; }
    public void setTemplateVersion(String value) { this.templateVersion = value; }
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getQuestionBankId() { return questionBankId; }
    public void setQuestionBankId(String questionBankId) { this.questionBankId = questionBankId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getFileKey() { return fileKey; }
    public void setFileKey(String fileKey) { this.fileKey = fileKey; }
    public String getConfirmToken() { return confirmToken; }
    public void setConfirmToken(String confirmToken) { this.confirmToken = confirmToken; }
    public int getImportableCount() { return importableCount; }
    public void setImportableCount(int importableCount) { this.importableCount = importableCount; }
    public int getErrorCount() { return errorCount; }
    public void setErrorCount(int errorCount) { this.errorCount = errorCount; }
    public String getPreviewJson() { return previewJson; }
    public void setPreviewJson(String previewJson) { this.previewJson = previewJson; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
