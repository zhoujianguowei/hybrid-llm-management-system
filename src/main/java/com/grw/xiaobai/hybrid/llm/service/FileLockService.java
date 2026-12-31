package com.grw.xiaobai.hybrid.llm.service;

import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationRequest;
import com.grw.xiaobai.hybrid.llm.entity.file.LockResult;

/**
 * 文件操作源路径锁服务（内存前缀树）。
 */
public interface FileLockService {

    LockResult acquire(FileOperationRequest request);

    void release(FileOperationRequest request);
}
