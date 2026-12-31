package com.grw.xiaobai.hybrid.llm.service;

import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationRequest;
import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationResponse;
import com.grw.xiaobai.hybrid.llm.entity.file.FolderSummaryResponse;

import java.util.List;

/**
 * 文件批量操作服务：操作执行、进度缓存与取消。
 */
public interface FileOperationService {

    FileOperationResponse executeOperation(FileOperationRequest request);

    FolderSummaryResponse getFolderSummary(String path);

    boolean cancelOperation(String operationId);

    List<FileOperationResponse> listOperations();
}
