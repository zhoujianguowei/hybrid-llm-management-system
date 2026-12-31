package com.grw.xiaobai.hybrid.llm.entity.file;

import lombok.Data;

/**
 * 文件树扫描统计；truncated 表示扫描因数量上限被截断，实际数量可能已超过上限。
 */
@Data
public class TreeStats {
    private long count;
    private long fileCount;
    private long folderCount;
    private long bytes;
    private boolean truncated;
}
