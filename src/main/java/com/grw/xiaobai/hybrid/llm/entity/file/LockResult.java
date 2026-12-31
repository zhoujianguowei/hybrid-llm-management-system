package com.grw.xiaobai.hybrid.llm.entity.file;

import com.grw.xiaobai.hybrid.llm.enums.LockFailReason;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 锁获取结果，只返回成功标记与失败原因列表。
 */
@Data
public class LockResult {
    private boolean success;
    private List<LockFailReason> failReasons = new ArrayList<>();

    public static LockResult ok() {
        LockResult result = new LockResult();
        result.setSuccess(true);
        return result;
    }

    public static LockResult fail(List<LockFailReason> reasons) {
        LockResult result = new LockResult();
        result.setSuccess(false);
        result.setFailReasons(reasons == null ? new ArrayList<>() : reasons);
        return result;
    }
}
