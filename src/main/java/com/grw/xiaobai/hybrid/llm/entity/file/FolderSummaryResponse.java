package com.grw.xiaobai.hybrid.llm.entity.file;

import lombok.Data;

/**
 * 文件夹统计信息。
 */
@Data
public class FolderSummaryResponse {
    private String path;
    private String name;
    private Long lastModified;
    private Long fileCount;
    private Long folderCount;
    private Long totalSize;
    /**
     * 扫描是否因数量上限被截断；true 表示实际数量可能已超过限制。
     */
    private boolean truncated;
}
