package com.grw.xiaobai.hybrid.llm.entity.file;

import com.grw.xiaobai.hybrid.llm.enums.FileOperationEnum;
import com.grw.xiaobai.hybrid.llm.enums.FileOperationStatus;
import lombok.Getter;
import lombok.Setter;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 内存中的文件操作进度对象，计数器与失败原因自行维护。
 */
@Setter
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
    private final AtomicLong previousTransferredBytesLength = new AtomicLong();
    private final AtomicLong previousTimeInMillis = new AtomicLong();
    private final AtomicLong currentTimeInMillis = new AtomicLong();

    private volatile String currentPath;
    private final Map<String, AtomicLong> failedReasonCounters = new ConcurrentHashMap<>();

    private final long createdTime;
    private volatile long completedTime;

    public FileOperationProgress(String operationId, String username, FileOperationEnum operation, String targetPath) {
        this.operationId = operationId;
        this.username = username;
        this.operation = operation;
        this.targetPath = targetPath;
        long now = System.currentTimeMillis();
        this.createdTime = now;
        this.currentTimeInMillis.set(now);
    }

    /**
     * 取消运行中的操作：立即把状态置为 CANCELLED，让列表接口马上返回新状态；
     * 工作线程随后在检查点停止并释放锁。原子校验 RUNNING，避免与完成/失败竞态。
     */
    public synchronized boolean cancel() {
        if (this.status != FileOperationStatus.RUNNING) {
            return false;
        }
        long now = System.currentTimeMillis();
        this.status = FileOperationStatus.CANCELLED;
        this.completedTime = now;
        this.currentTimeInMillis.set(now);
        return true;
    }

    public boolean isCancelled() {
        return status == FileOperationStatus.CANCELLED;
    }

    public synchronized void markCompleted() {
        if (status == FileOperationStatus.CANCELLED) {
            return;
        }
        long now = System.currentTimeMillis();
        this.status = FileOperationStatus.COMPLETED;
        this.completedTime = now;
        this.currentTimeInMillis.set(now);
    }

    public synchronized void markFailed(String reasonKey) {
        if (status == FileOperationStatus.CANCELLED) {
            return;
        }
        if (reasonKey != null && !reasonKey.trim().isEmpty()) {
            failedCount.incrementAndGet();
            failedReasonCounters.computeIfAbsent(reasonKey, k -> new AtomicLong()).incrementAndGet();
        }
        long now = System.currentTimeMillis();
        this.status = FileOperationStatus.FAILED;
        this.completedTime = now;
        this.currentTimeInMillis.set(now);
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
        response.setCompletedTime(completedTime > 0 ? completedTime : null);

        long transferred = transferredBytesLength.get();
        long totalBytes = totalBytesLength.get();
        long doneCount = successCount.get() + skipCount.get() + failedCount.get();
        long totalCountValue = totalCount.get();
        double progressPercentage;
        if (status == FileOperationStatus.COMPLETED) {
            progressPercentage = 100.0;
        } else if (totalCountValue > 0) {
            progressPercentage = Math.min(100.0, transferred * 100.0 / totalBytes);
        } else if (totalBytes > 0) {
            progressPercentage = Math.min(100.0, doneCount * 100.0 / totalCountValue);
        } else {
            progressPercentage = 0.0;
        }
        long currentTime = currentTimeInMillis.get();
        long previousTime = previousTimeInMillis.get();
        long previousBytes = previousTransferredBytesLength.get();
        long transferSpeed = 0L;
        if (status == FileOperationStatus.RUNNING && currentTime > previousTime && transferred > previousBytes) {
            transferSpeed = (transferred - previousBytes) * 1000L / (currentTime - previousTime);
        }
        Long estimatedRemainingTime = null;
        if (status == FileOperationStatus.RUNNING) {
            long remainingBytes = Math.max(0L, totalBytes - transferred);
            if (remainingBytes == 0L) {
                estimatedRemainingTime = 0L;
            } else if (transferSpeed > 0L) {
                estimatedRemainingTime = remainingBytes * 1000L / transferSpeed;
            }
        }
        response.setCurrentTimeInMillis(currentTime);
        response.setProgressPercentage(progressPercentage);
        response.setTransferSpeed(transferSpeed);
        response.setEstimatedRemainingTime(estimatedRemainingTime);
        return response;
    }
}
