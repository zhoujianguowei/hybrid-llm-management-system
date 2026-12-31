package com.grw.xiaobai.hybrid.llm.entity.file;

import com.grw.xiaobai.hybrid.llm.enums.FileOperationEnum;
import com.grw.xiaobai.hybrid.llm.enums.FileOperationStatus;
import lombok.Getter;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 内存中的文件操作进度对象，计数器与失败原因自行维护。
 */
@Getter
public class FileOperationProgress {
    private final String operationId;
    private final String username;
    private final FileOperationEnum operation;
    private final String targetPath;

    private volatile FileOperationStatus status = FileOperationStatus.RUNNING;
    private final AtomicLong totalCount = new AtomicLong();
    private final AtomicLong successCount = new AtomicLong();
    private final AtomicLong skipCount = new AtomicLong();
    private final AtomicLong failedCount = new AtomicLong();
    private final AtomicLong totalBytesLength = new AtomicLong();
    private final AtomicLong transferredBytesLength = new AtomicLong();

    private volatile String currentPath;
    private volatile boolean cancelRequested = false;
    private final Map<String, AtomicLong> failedReasonCounters = new ConcurrentHashMap<>();

    private final long createdTime;
    private volatile long updatedTime;
    private volatile long completedTime;

    public FileOperationProgress(String operationId, String username, FileOperationEnum operation, String targetPath) {
        this.operationId = operationId;
        this.username = username;
        this.operation = operation;
        this.targetPath = targetPath;
        long now = System.currentTimeMillis();
        this.createdTime = now;
        this.updatedTime = now;
    }

    public void setTotal(long count, long bytes) {
        totalCount.set(Math.max(0, count));
        totalBytesLength.set(Math.max(0, bytes));
        this.updatedTime = System.currentTimeMillis();
    }

    public void addSuccess(long bytes) {
        successCount.incrementAndGet();
        if (bytes > 0) {
            transferredBytesLength.addAndGet(bytes);
        }
        this.updatedTime = System.currentTimeMillis();
    }

    public void addSuccessCount(long count, long bytes) {
        successCount.addAndGet(Math.max(0, count));
        if (bytes > 0) {
            transferredBytesLength.addAndGet(bytes);
        }
        this.updatedTime = System.currentTimeMillis();
    }

    public void addSkip(long count) {
        skipCount.addAndGet(Math.max(0, count));
        this.updatedTime = System.currentTimeMillis();
    }

    public void addFailed(String reasonKey) {
        failedCount.incrementAndGet();
        addFailedReason(reasonKey);
        this.updatedTime = System.currentTimeMillis();
    }

    public void addFailedReason(String reasonKey) {
        String key = (reasonKey == null || reasonKey.trim().isEmpty()) ? "file.operation_failed" : reasonKey;
        failedReasonCounters.computeIfAbsent(key, k -> new AtomicLong()).incrementAndGet();
    }

    public void addTransferredBytes(long delta) {
        if (delta > 0) {
            transferredBytesLength.addAndGet(delta);
        }
        this.updatedTime = System.currentTimeMillis();
    }

    public void setCurrentPath(String path) {
        this.currentPath = path;
        this.updatedTime = System.currentTimeMillis();
    }

    public void requestCancel() {
        this.cancelRequested = true;
        this.updatedTime = System.currentTimeMillis();
    }

    public boolean isCancelled() {
        return cancelRequested;
    }

    public void markCompleted() {
        long now = System.currentTimeMillis();
        this.status = FileOperationStatus.COMPLETED;
        this.completedTime = now;
        this.updatedTime = now;
    }

    public void markFailed(String reasonKey) {
        if (reasonKey != null && !reasonKey.trim().isEmpty()) {
            addFailed(reasonKey);
        }
        long now = System.currentTimeMillis();
        this.status = FileOperationStatus.FAILED;
        this.completedTime = now;
        this.updatedTime = now;
    }

    public void markCancelled() {
        long now = System.currentTimeMillis();
        this.status = FileOperationStatus.CANCELLED;
        this.completedTime = now;
        this.updatedTime = now;
    }

    public FileOperationResponse toResponse() {
        FileOperationResponse response = new FileOperationResponse();
        response.setOperationId(operationId);
        response.setOperation(operation);
        response.setStatus(status);
        response.setTotalCount(totalCount.get());
        response.setSuccessCount(successCount.get());
        response.setSkipCount(skipCount.get());
        response.setFailedCount(failedCount.get());
        response.setTotalBytesLength(totalBytesLength.get());
        response.setTransferredBytesLength(transferredBytesLength.get());
        response.setCurrentPath(currentPath);
        response.setTargetPath(targetPath);
        Map<String, Long> reasons = new HashMap<>();
        for (Map.Entry<String, AtomicLong> entry : failedReasonCounters.entrySet()) {
            reasons.put(entry.getKey(), entry.getValue().get());
        }
        response.setFailedReasons(reasons);
        response.setCreatedTime(createdTime);
        response.setUpdatedTime(updatedTime);
        response.setCompletedTime(completedTime > 0 ? completedTime : null);
        return response;
    }
}
