package com.grw.xiaobai.hybrid.llm.entity.file;

import com.grw.xiaobai.hybrid.llm.enums.FileOperationEnum;
import com.grw.xiaobai.hybrid.llm.enums.FileOperationStatus;
import lombok.Data;

import java.util.HashMap;
import java.util.Map;

/**
 * 文件 operation 进度快照，供 /file/operation/list 返回。
 */
@Data
public class FileOperationResponse {
    private String operationId;
    private FileOperationEnum operation;
    private FileOperationStatus status;
    private long totalCount;
    private long successCount;
    private long skipCount;
    private long failedCount;
    private long totalBytesLength;
    private long transferredBytesLength;
    private String currentPath;
    private String targetPath;
    private Map<String, Long> failedReasons = new HashMap<>();
    private Long createdTime;
    private Long completedTime;
    private long currentTimeInMillis;
    private double progressPercentage;
    private long transferSpeed;
    private Long estimatedRemainingTime;
}
