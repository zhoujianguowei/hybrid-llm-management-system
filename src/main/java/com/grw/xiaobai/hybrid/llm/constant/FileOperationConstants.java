package com.grw.xiaobai.hybrid.llm.constant;

/**
 * 文件批量操作相关常量。
 */
public final class FileOperationConstants {
    public static final int MAX_SELECTION_COUNT = 1000;
    public static final long MAX_TOTAL_COUNT = 10000L;
    public static final long OPERATION_CACHE_TTL_MINUTES = 1440L; // 24 小时：兜底数百 GB 大文件在慢盘上的超长拷贝
    public static final long OPERATION_CACHE_MAX_SIZE = 1000L;

    private FileOperationConstants() {
    }
}
