package com.examsystem.modules.organization;

import com.examsystem.common.BusinessException;
import com.examsystem.common.ErrorCode;
import com.examsystem.common.storage.FileStore;
import com.examsystem.modules.audit.AuditService;
import com.examsystem.modules.organization.entity.EmployeeCredentialBatch;
import com.examsystem.modules.organization.repository.EmployeeCredentialBatchRepository;
import com.examsystem.security.SecurityUtils;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;

@Service
class CredentialDownloadService {

    private final EmployeeCredentialBatchRepository credentialBatchRepository;
    private final FileStore fileStore;
    private final AuditService auditService;

    CredentialDownloadService(
            EmployeeCredentialBatchRepository credentialBatchRepository,
            FileStore fileStore,
            AuditService auditService
    ) {
        this.credentialBatchRepository = credentialBatchRepository;
        this.fileStore = fileStore;
        this.auditService = auditService;
    }

    @FunctionalInterface
    interface CredentialWriter {
        void write(byte[] bytes) throws IOException;
    }

    @Transactional(rollbackFor = IOException.class, noRollbackFor = BusinessException.class)
    public void downloadCredentialBatch(String batchId, CredentialWriter writer) throws IOException {
        EmployeeCredentialBatch batch = credentialBatchRepository.findLockedById(batchId)
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "凭据批次不存在", 404));
        if (!batch.getCreatedBy().equals(SecurityUtils.requirePrincipal().getEmployeeId())) {
            throw BusinessException.of(ErrorCode.SEC_FORBIDDEN, "无权下载该凭据批次", 403);
        }
        if (batch.getDownloadedAt() != null) {
            throw BusinessException.of(ErrorCode.ORG_CREDENTIAL_ALREADY_DOWNLOADED, "凭据已下载过", 410);
        }
        if (!batch.getExpiresAt().isAfter(Instant.now())) {
            if (batch.getFileKey() != null) {
                removeCredentialFile(batch);
                auditService.log("credential.expire", "EmployeeCredentialBatch", batchId, null,
                        Map.of("expired", true, "removed", batch.getFileKey() == null), "凭据已过期");
            }
            throw BusinessException.of(ErrorCode.ORG_CREDENTIAL_BATCH_EXPIRED, "凭据批次已过期", 410);
        }
        Resource content = fileStore.read(batch.getFileKey())
                .orElseThrow(() -> BusinessException.of(ErrorCode.NOT_FOUND, "凭据文件不存在", 404));
        // Keep the batch locked until the complete response is written. An I/O error allows retry.
        writer.write(content.getContentAsByteArray());
        batch.setDownloadedAt(Instant.now());
        removeCredentialFile(batch);
        auditService.log("credential.download", "EmployeeCredentialBatch", batchId,
                Map.of("downloaded", false), Map.of("downloaded", true), "首次下载完成");
    }

    private void removeCredentialFile(EmployeeCredentialBatch batch) {
        if (batch.getFileKey() != null) {
            try {
                fileStore.delete(batch.getFileKey());
                batch.setFileKey(null);
            } catch (RuntimeException ex) {
                // Keep the file key for retention retries. Expiry/downloadedAt blocks any later access.
                auditService.log("credential.cleanupPending", "EmployeeCredentialBatch", batch.getId(),
                        null, Map.of("retry", true), "清理失败，待定时重试");
            }
        }
    }
}
