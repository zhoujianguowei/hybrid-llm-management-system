package com.grw.xiaobai.hybrid.llm.entity.file;

import com.grw.xiaobai.hybrid.llm.constant.FileOperationConstants;
import com.grw.xiaobai.hybrid.llm.enums.FileOperationEnum;
import lombok.Data;
import org.apache.commons.lang3.StringUtils;

import javax.validation.constraints.AssertTrue;
import javax.validation.constraints.NotEmpty;
import javax.validation.constraints.NotNull;
import javax.validation.constraints.Size;
import java.util.ArrayList;
import java.util.List;

/**
 * 单文件/多文件统一操作请求。
 */
@Data
public class FileOperationRequest {
    /**
     * 本次操作的唯一 ID，由 FileOperationServiceImpl 在获取锁前生成并回填。
     */
    private String operationId;
    @NotNull(message = "Operation must not be null")
    private FileOperationEnum operation;
    /**
     * 最外层选中路径，最多 1000 个。
     */
    @NotEmpty(message = "pathList must not be empty")
    @Size(max = FileOperationConstants.MAX_SELECTION_COUNT, min = 1, message = "Too many selected paths, max 1000")
    private List<String> pathList = new ArrayList<>();
    /**
     * 目标目录，DELETE 时为空。
     */
    private String targetPath;
    private String clientRequestId;

    @AssertTrue(message = "pathList must not contain blank path")
    public boolean isPathListValid() {
        if (pathList == null) {
            return true;
        }
        for (String path : pathList) {
            if (StringUtils.isBlank(path)) {
                return false;
            }
        }
        return true;
    }

    @AssertTrue(message = "targetPath must be empty for DELETE operation")
    public boolean isDeleteTargetPathValid() {
        return operation != FileOperationEnum.DELETE || StringUtils.isBlank(targetPath);
    }

    @AssertTrue(message = "targetPath is required for non-DELETE operation")
    public boolean isTargetPathValid() {
        return operation == null || operation == FileOperationEnum.DELETE || StringUtils.isNotBlank(targetPath);
    }
}
