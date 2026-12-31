package com.grw.xiaobai.hybrid.llm.enums;

/**
 * 文件操作进度状态，只有进行中和三种结束状态。
 */
public enum FileOperationStatus {
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED
}
