package com.grw.xiaobai.hybrid.llm.service.impl;

import com.google.common.collect.Lists;
import com.grw.xiaobai.hybrid.llm.constant.FilePermissionMask;
import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationRequest;
import com.grw.xiaobai.hybrid.llm.entity.file.FilePermissionTree;
import com.grw.xiaobai.hybrid.llm.entity.file.LockResult;
import com.grw.xiaobai.hybrid.llm.enums.FileOperationEnum;
import com.grw.xiaobai.hybrid.llm.enums.LockFailReason;
import com.grw.xiaobai.hybrid.llm.enums.LockMode;
import com.grw.xiaobai.hybrid.llm.service.FileLockService;
import com.grw.xiaobai.hybrid.llm.service.FilePermissionService;
import com.grw.xiaobai.hybrid.llm.utils.FileOperationUtils;
import lombok.Getter;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 基于内存路径前缀树的文件操作锁，逻辑参考 FilePermissionTree。
 * 只维护 Trie 节点状态/计数/树结构，不维护 operationId 映射，不记录占用用户名。
 * COPY/MOVE 除源路径外同时锁定目标路径，避免并发写入同一目标。
 */
@Service
public class FileLockServiceImpl implements FileLockService {
    private static final boolean WINDOWS = File.separatorChar == '\\';

    private final Object mutex = new Object();
    private final LockNode root = new LockNode("", "", null);
    @Resource
    private FilePermissionService filePermissionService;

    @Override
    public LockResult acquire(FileOperationRequest request) {
        if (!hasPermission(request)) {
            return LockResult.fail(Lists.newArrayList(LockFailReason.PERMISSION_REJECT));
        }
        Map<String, LockMode> lockEntries = buildLockEntries(request);
        synchronized (mutex) {
            // 先完成全部路径冲突检测，任一冲突直接返回，不产生部分加锁
            for (Map.Entry<String, LockMode> entry : lockEntries.entrySet()) {
                String path = entry.getKey();
                LockMode mode = entry.getValue();
                boolean isDirectory = Files.isDirectory(Paths.get(path), LinkOption.NOFOLLOW_LINKS);
                LockFailReason conflict = isDirectory
                        ? checkDirectoryConflict(path, mode)
                        : checkFileConflict(path, mode);
                if (conflict != null) {
                    return LockResult.fail(Lists.newArrayList(conflict));
                }
            }
            // 全部检测通过后再统一加锁
            for (Map.Entry<String, LockMode> entry : lockEntries.entrySet()) {
                applyLock(entry.getKey(), entry.getValue());
            }
            return LockResult.ok();
        }
    }

    @Override
    public void release(FileOperationRequest request) {
        Map<String, LockMode> lockEntries = buildLockEntries(request);
        synchronized (mutex) {
            for (Map.Entry<String, LockMode> entry : lockEntries.entrySet()) {
                releasePath(entry.getKey(), entry.getValue());
            }
        }
    }


    private boolean hasPermission(FileOperationRequest request) {
        FileOperationEnum operation = request.getOperation();
        int sourceMask = operation == FileOperationEnum.COPY
                ? FilePermissionMask.READ_MASK : FilePermissionMask.DELETE_MASK;
        for (String rawPath : request.getPathList()) {
            String path = FileOperationUtils.canonicalizePath(rawPath).toString();
            if (!filePermissionService.checkPermission(path, sourceMask)) {
                return false;
            }
            if (operation == FileOperationEnum.COPY
                    && !filePermissionService.checkPermission(path, FilePermissionMask.DOWNLOAD_MASK)) {
                return false;
            }
            if (operation != FileOperationEnum.COPY && filePermissionService.isPathExplicitlyProtected(path)) {
                return false;
            }
        }
        if (operation == FileOperationEnum.DELETE) {
            return true;
        }
        String targetPath = request.getTargetPath();
        if (targetPath == null || targetPath.trim().isEmpty()) {
            return true;
        }
        return filePermissionService.checkPermission(
                FileOperationUtils.canonicalizePath(targetPath).toString(), FilePermissionMask.UPLOAD_MASK);
    }

    private LockMode lockMode(FileOperationEnum operation) {
        return operation == FileOperationEnum.COPY ? LockMode.READ : LockMode.WRITE;
    }

    /**
     * 组装本次操作需要持有的锁：源路径按操作类型取读/写锁，
     * COPY/MOVE 额外对目标最终路径加写锁；同一路径合并为最强锁模式。
     */
    private Map<String, LockMode> buildLockEntries(FileOperationRequest request) {
        LockMode sourceMode = lockMode(request.getOperation());
        Map<String, LockMode> entries = new LinkedHashMap<>();
        for (String rawPath : request.getPathList()) {
            putLock(entries, normalizeLockPath(rawPath), sourceMode);
        }
        String targetPath = request.getTargetPath();
        if (request.getOperation() != FileOperationEnum.DELETE
                && targetPath != null && !targetPath.trim().isEmpty()) {
            Path targetDir = Paths.get(targetPath);
            for (String rawPath : request.getPathList()) {
                Path fileName = Paths.get(rawPath).getFileName();
                if (fileName == null) {
                    continue;
                }
                Path target = targetDir.resolve(fileName.toString());
                putLock(entries, normalizeLockPath(target.toString()), LockMode.WRITE);
            }
        }
        return entries;
    }

    private void putLock(Map<String, LockMode> entries, String path, LockMode mode) {
        LockMode existing = entries.get(path);
        if (existing == null || (existing == LockMode.READ && mode == LockMode.WRITE)) {
            entries.put(path, mode);
        }
    }

    private String normalizeLockPath(String rawPath) {
        return FilePermissionTree.normalizePath(FileOperationUtils.canonicalizePath(rawPath).toString());
    }

    private String segmentKey(String segment) {
        return WINDOWS ? segment.toLowerCase(Locale.ROOT) : segment;
    }

    private LockNode createNode(String normalizedPath) {
        List<String> nameList = FilePermissionTree.splitPath(normalizedPath);
        LockNode childNode = null;
        LockNode parentNode = root;
        for (String childName : nameList) {
            String key = segmentKey(childName);
            childNode = parentNode.getChildrenMap().get(key);
            if (childNode == null) {
                childNode = new LockNode(childName, joinPath(parentNode.getPath(), childName), parentNode);
                parentNode.childrenMap.put(key, childNode);
            }
            parentNode = childNode;
        }
        return childNode;
    }


    private String joinPath(String parentPath, String segment) {
        if (parentPath == null || parentPath.isEmpty()) {
            return segment;
        }
        if (parentPath.endsWith("/")) {
            return parentPath + segment;
        }
        return parentPath + "/" + segment;
    }

    private LockNode findNearest(String normalizedPath, boolean[] self) {
        LockNode node = root;
        self[0] = true;
        for (String segment : FilePermissionTree.splitPath(normalizedPath)) {
            LockNode child = node.childrenMap.get(segmentKey(segment));
            if (child == null) {
                self[0] = false;
                break;
            }
            node = child;
        }
        return node;
    }

    /**
     * 文件/路径冲突检测：先看自身节点，再看最近的已锁祖先。
     */
    private LockFailReason checkFileConflict(String path, LockMode mode) {
        boolean[] self = new boolean[]{false};
        LockNode exact = findNearest(path, self);
        LockNode locked = null;
        LockNode node = exact;
        while (node != null && node != root) {
            if (node.hasOwnLock()) {
                locked = node;
                break;
            }
            node = node.parent;
        }
        if (locked == null) {
            return null;
        }
        if (locked.writeLocked) {
            return !self[0] ? LockFailReason.DIRECTORY_WRITE_LOCKED
                    : LockFailReason.FILE_WRITE_LOCKED;
        }
        if (mode == LockMode.WRITE && locked.readCount > 0) {
            return !self[0] ? LockFailReason.DIRECTORY_READ_LOCKED
                    : LockFailReason.FILE_READ_LOCKED;
        }
        return null;
    }

    /**
     * 目录冲突检测：检查目录子树内是否已有读/写锁。
     */
    private LockFailReason checkDirectoryConflict(String normalizedPath, LockMode mode) {
        LockNode node = findNearest(normalizedPath, new boolean[1]);
        if (mode == LockMode.WRITE) {
            if (node.writeLocked || node.subtreeWriteCount > 0) {
                return LockFailReason.DIRECTORY_WRITE_LOCKED;
            }
            if (node.readCount > 0 || node.subtreeReadCount > 0) {
                return LockFailReason.DIRECTORY_READ_LOCKED;
            }
        } else if (node.writeLocked || node.subtreeWriteCount > 0) {
            return LockFailReason.DIRECTORY_WRITE_LOCKED;
        }
        return null;
    }

    private void applyLock(String normalizedPath, LockMode mode) {
        LockNode node = createNode(normalizedPath);
        if (mode == LockMode.WRITE) {
            node.writeLocked = true;
            node.readCount = 0;
        } else {
            node.readCount++;
        }
        adjustSubtreeCount(node.getParent(), mode, 1);
    }

    private void adjustSubtreeCount(LockNode node, LockMode mode, int delta) {
        for (LockNode n = node; n != null; n = n.parent) {
            if (mode == LockMode.WRITE) {
                n.subtreeWriteCount = n.subtreeWriteCount + delta;
            } else {
                n.subtreeReadCount = n.subtreeReadCount + delta;
            }
        }
    }

    private void releasePath(String normalizedPath, LockMode mode) {
        boolean[] self = new boolean[]{false};
        LockNode node = findNearest(normalizedPath, self);
        if (!self[0]) {
            return;
        }
        if (mode == LockMode.WRITE && node.writeLocked) {
            node.writeLocked = false;
            node.readCount = 0;
            adjustSubtreeCount(node.parent, LockMode.WRITE, -1);
        } else if (mode == LockMode.READ && node.readCount > 0) {
            node.readCount--;
            adjustSubtreeCount(node.parent, LockMode.READ, -1);
        }
        pruneIdleUpwards(node);
    }

    private void pruneIdleUpwards(LockNode node) {
        while (node != null && node != root && node.isIdle()) {
            LockNode parent = node.parent;
            if (parent != null) {
                parent.childrenMap.remove(segmentKey(node.name));
            }
            node = parent;
        }
    }

    @Getter
    static class LockNode {
        private final String name;
        private final String path;
        private final LockNode parent;
        private final Map<String, LockNode> childrenMap = new HashMap<>();
        private boolean writeLocked = false;
        private int readCount = 0;
        private int subtreeReadCount = 0;
        private int subtreeWriteCount = 0;

        LockNode(String name, String path, LockNode parent) {
            this.name = name;
            this.path = path;
            this.parent = parent;
        }

        boolean hasOwnLock() {
            return writeLocked || readCount > 0;
        }

        boolean isIdle() {
            return !writeLocked
                    && readCount == 0
                    && subtreeReadCount == 0
                    && subtreeWriteCount == 0
                    && childrenMap.isEmpty();
        }
    }
}
