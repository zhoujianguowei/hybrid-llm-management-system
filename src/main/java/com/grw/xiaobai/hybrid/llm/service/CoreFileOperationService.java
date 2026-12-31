package com.grw.xiaobai.hybrid.llm.service;

import com.grw.xiaobai.hybrid.llm.entity.file.UploadTask;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.BiFunction;

public interface CoreFileOperationService {
    boolean isTerminated(String status);

    boolean checkDiskSpace(String path, long requiredSpace);

    boolean checkFileExists(String targetPath, String fileName);

    File getTempFile(UploadTask task);

    void writeChunkToFile(File tempFile, long offset, InputStream inputStream) throws IOException;

    void initTempFile(File tempFile, long totalSize) throws IOException;

    void deleteTempFile(String tempFilePath);

    ValidationResult validateUploadTask(UploadTask task, String username);

    /**
     * 复制单个文件，目标已存在时跳过并返回 SKIP。
     * 源不存在或不是文件抛 NoSuchFileException；拷贝失败抛 IOException。
     */
    ItemResult copyFile(String sourcePath, String targetPath) throws IOException;

    /**
     * 带进度回调的复制：每写入一块回调 (null, 已写字节数)，返回 false 表示取消并清理半成品；
     * 异常时回调 (异常, 0) 供调用方回滚进度。
     */
    ItemResult copyFile(String sourcePath, String targetPath,
                        BiFunction<Throwable, Long, Boolean> progressCallback) throws IOException;

    /**
     * 移动单个文件（跨设备时退化为复制+删除），目标已存在时跳过并返回 SKIP。
     * 预检异常同 copyFile；rename 失败抛 IOException。
     */
    ItemResult moveFile(String sourcePath, String targetPath) throws IOException;

    /**
     * 带进度回调的移动：同盘移动为原子重命名不产生复制进度；跨盘移动复用带回调复制，
     * 复制成功后再删除源文件，取消/失败时源文件保持不变。
     */
    ItemResult moveFile(String sourcePath, String targetPath,
                        BiFunction<Throwable, Long, Boolean> progressCallback) throws IOException;

    enum ItemResult {
        SUCCESS,
        SKIP,
        CANCELLED
    }

    class ValidationResult {
        private final UploadTask task;
        private final boolean isValid;
        private final String errorMessage;
        private final int errorCode;
        private final String msgKey;

        public ValidationResult(UploadTask task, boolean isValid, String errorMessage, int errorCode, String msgKey) {
            this.task = task;
            this.isValid = isValid;
            this.errorMessage = errorMessage;
            this.errorCode = errorCode;
            this.msgKey = msgKey;
        }

        public UploadTask getTask() {
            return task;
        }

        public boolean isValid() {
            return isValid;
        }

        public String getErrorMessage() {
            return errorMessage;
        }

        public int getErrorCode() {
            return errorCode;
        }

        public String getMsgKey() {
            return msgKey;
        }

        public static ValidationResult success(UploadTask task) {
            return new ValidationResult(task, true, null, 0, null);
        }

        public static ValidationResult fail(int errorCode, String errorMessage) {
            return new ValidationResult(null, false, errorMessage, errorCode, null);
        }

        public static ValidationResult fail(int errorCode, String msgKey, String errorMessage) {
            return new ValidationResult(null, false, errorMessage, errorCode, msgKey);
        }
    }
}
