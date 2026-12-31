package com.grw.xiaobai.hybrid.llm.enums;

/**
 * 文件锁冲突原因，前端按枚举映射国际化文案。
 */
public enum LockFailReason {
    FILE_READ_LOCKED,
    FILE_WRITE_LOCKED,
    DIRECTORY_READ_LOCKED,
    DIRECTORY_WRITE_LOCKED,
    PATH_CONFLICT,
    PERMISSION_REJECT,
    LOCK_CONFLICT
}
