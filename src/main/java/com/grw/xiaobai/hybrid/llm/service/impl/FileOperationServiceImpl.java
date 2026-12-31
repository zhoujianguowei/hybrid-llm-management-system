package com.grw.xiaobai.hybrid.llm.service.impl;

import cn.hutool.core.io.FileUtil;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.grw.xiaobai.hybrid.llm.constant.FileOperationConstants;
import com.grw.xiaobai.hybrid.llm.constant.ThreadPoolConstants;
import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationProgress;
import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationRequest;
import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationResponse;
import com.grw.xiaobai.hybrid.llm.entity.file.FolderSummaryResponse;
import com.grw.xiaobai.hybrid.llm.entity.file.LockResult;
import com.grw.xiaobai.hybrid.llm.entity.file.TreeStats;
import com.grw.xiaobai.hybrid.llm.enums.FileOperationEnum;
import com.grw.xiaobai.hybrid.llm.enums.LockFailReason;
import com.grw.xiaobai.hybrid.llm.exception.BusinessLogicException;
import com.grw.xiaobai.hybrid.llm.service.CoreFileOperationService;
import com.grw.xiaobai.hybrid.llm.service.FileLockService;
import com.grw.xiaobai.hybrid.llm.service.FileOperationService;
import com.grw.xiaobai.hybrid.llm.service.UserService;
import com.grw.xiaobai.hybrid.llm.utils.FileOperationUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;

@Service
public class FileOperationServiceImpl implements FileOperationService {
    private static final Logger LOGGER = LoggerFactory.getLogger(FileOperationServiceImpl.class);

    @Resource
    private UserService userService;
    @Resource
    private FileLockService fileLockService;
    @Resource
    private CoreFileOperationService coreFileOperationService;
    @Resource(name = ThreadPoolConstants.FILE_OPERATION_THREAD_POOL_EXECUTOR)
    private ExecutorService fileOperationThreadPoolExecutor;

    /**
     * operationId -> progress，超过 OPERATION_CACHE_TTL_MINUTES 未访问则过期；RUNNING 期间访问缓存自动续期。
     */
    private final Cache<String, FileOperationProgress> operationCache = CacheBuilder.newBuilder()
            .maximumSize(FileOperationConstants.OPERATION_CACHE_MAX_SIZE)
            .expireAfterAccess(FileOperationConstants.OPERATION_CACHE_TTL_MINUTES, TimeUnit.MINUTES)
            .build();

    @Override
    public FileOperationResponse executeOperation(FileOperationRequest request) {
        normalizeOperationPaths(request);
        validateTargetNotInsideSource(request);

        long[] accumulatedCount = new long[1];
        long totalCount = 0L;
        long totalBytes = 0L;
        boolean scanTruncated = false;
        for (String pathStr : request.getPathList()) {
            TreeStats stats = FileOperationUtils.scanTree(Paths.get(pathStr), true, -1,
                    FileOperationConstants.MAX_TOTAL_COUNT, accumulatedCount);
            if (stats.getCount() == 0) {
                stats.setCount(1);
            }
            scanTruncated = scanTruncated || stats.isTruncated();
            totalCount += stats.getCount();
            totalBytes += stats.getBytes();
            if (scanTruncated || totalCount > FileOperationConstants.MAX_TOTAL_COUNT) {
                break;
            }
        }
        if (scanTruncated || totalCount > FileOperationConstants.MAX_TOTAL_COUNT) {
            throw BusinessLogicException.builder()
                    .msgKey("file.operation_total_count_exceeded")
                    .msg("Too many files and folders, max 10000")
                    .build();
        }
        if (request.getOperation() != FileOperationEnum.DELETE) {
            checkTargetDiskSpace(request.getTargetPath(), totalBytes);
        }

        LockResult lockResult = fileLockService.acquire(request);
        if (!lockResult.isSuccess()) {
            boolean permissionDenied = lockResult.getFailReasons().contains(LockFailReason.PERMISSION_REJECT);
            throw BusinessLogicException.builder()
                    .msgKey(permissionDenied ? "file.operation_permission_denied" : "file.operation_locked")
                    .msg(permissionDenied ? "File operation permission denied" : "File operation locked")
                    .logicErrorDetail(lockResult.getFailReasons().toString())
                    .build();
        }
        FileOperationProgress progress = createOperation(request);
        progress.getTotalCount().set(Math.max(0, totalCount));
        progress.getTotalBytesLength().set(Math.max(0, totalBytes));
        long now = System.currentTimeMillis();
        progress.getPreviousTimeInMillis().set(now);
        progress.getCurrentTimeInMillis().set(now);
        progress.getPreviousTransferredBytesLength().set(0);
        try {
            fileOperationThreadPoolExecutor.submit(() -> executeOperationTask(request, progress));
        } catch (RuntimeException e) {
            // 任务未入队，没有任何人会替它释放锁；清理进度记录并释放锁后抛出不吞异常
            progress.markFailed("file.operation_failed");
            operationCache.invalidate(progress.getOperationId());
            fileLockService.release(request);
            throw e;
        }
        return progress.toResponse();
    }

    @Override
    public FolderSummaryResponse getFolderSummary(String path) {
        Path dir = normalizeExistingPath(path);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw BusinessLogicException.builder()
                    .msgKey("file.dir_not_found")
                    .msg("Directory does not exist: " + path)
                    .build();
        }
        TreeStats stats = FileOperationUtils.scanTree(dir, false, -1,
                FileOperationConstants.MAX_TOTAL_COUNT, new long[1]);

        FolderSummaryResponse response = new FolderSummaryResponse();
        response.setPath(dir.toString());
        response.setName(dir.getFileName() != null ? dir.getFileName().toString() : dir.toString());
        response.setLastModified(dir.toFile().lastModified());
        response.setFileCount(stats.getFileCount());
        response.setFolderCount(stats.getFolderCount());
        response.setTotalSize(stats.getBytes());
        response.setTruncated(stats.isTruncated());
        return response;
    }

    @Override
    public boolean cancelOperation(String operationId) {
        FileOperationProgress progress = operationCache.getIfPresent(operationId);
        if (progress == null || !progress.getUsername().equals(userService.getCurrentUser().getUsername())) {
            return false;
        }
        return progress.cancel();
    }

    @Override
    public List<FileOperationResponse> listOperations() {
        String username = userService.getCurrentUser().getUsername();
        List<FileOperationResponse> result = new ArrayList<>();
        for (FileOperationProgress progress : operationCache.asMap().values()) {
            if (username.equals(progress.getUsername())) {
                result.add(progress.toResponse());
            }
        }
        result.sort(Comparator.comparingLong(FileOperationResponse::getCurrentTimeInMillis).reversed());
        return result;
    }

    private FileOperationProgress createOperation(FileOperationRequest request) {
        String operationId = UUID.randomUUID().toString();
        request.setOperationId(operationId);
        FileOperationProgress progress = new FileOperationProgress(
                operationId, userService.getCurrentUser().getUsername(), request.getOperation(), request.getTargetPath());
        operationCache.put(operationId, progress);
        return progress;
    }

    /**
     * 统一归一化源路径和目标目录：解析 . / .. 与父目录符号链接，最后一段符号链接保持链接本身。
     * COPY/MOVE 的目标目录必须是已存在的目录。
     */
    private void normalizeOperationPaths(FileOperationRequest request) {
        try {
            List<String> canonicalPaths = new ArrayList<>(request.getPathList().size());
            for (String rawPath : request.getPathList()) {
                if (rawPath == null || rawPath.trim().isEmpty()) {
                    throw pathInvalidException(rawPath);
                }
                canonicalPaths.add(FileOperationUtils.canonicalizePath(rawPath).toString());
            }
            request.setPathList(canonicalPaths);
            if (request.getOperation() == FileOperationEnum.DELETE) {
                return;
            }
            String rawTarget = request.getTargetPath();
            if (rawTarget == null || rawTarget.trim().isEmpty()) {
                throw targetInvalidException(rawTarget);
            }
            Path targetDir = FileOperationUtils.canonicalizePath(rawTarget);
            if (Files.isSymbolicLink(targetDir)) {
                targetDir = targetDir.toRealPath();
            }
            if (!Files.isDirectory(targetDir, LinkOption.NOFOLLOW_LINKS)) {
                throw targetInvalidException(rawTarget);
            }
            request.setTargetPath(targetDir.toString());
        } catch (InvalidPathException e) {
            throw BusinessLogicException.builder()
                    .msgKey("file.operation_path_invalid")
                    .msg("Invalid path in request")
                    .logicErrorDetail(e.getMessage())
                    .build();
        } catch (IOException e) {
            throw BusinessLogicException.builder()
                    .msgKey("file.operation_target_invalid")
                    .msg("Invalid target directory")
                    .logicErrorDetail(e.getMessage())
                    .build();
        }
    }

    private BusinessLogicException pathInvalidException(String path) {
        return BusinessLogicException.builder()
                .msgKey("file.operation_path_invalid")
                .msg("Invalid path: " + path)
                .build();
    }

    private BusinessLogicException targetInvalidException(String path) {
        return BusinessLogicException.builder()
                .msgKey("file.operation_target_invalid")
                .msg("Target directory does not exist or is not a directory: " + path)
                .build();
    }

    private void validateTargetNotInsideSource(FileOperationRequest request) {
        if (request.getOperation() == FileOperationEnum.DELETE) {
            return;
        }
        Path target = Paths.get(request.getTargetPath());
        for (String sourceStr : request.getPathList()) {
            Path source = Paths.get(sourceStr);
            if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)
                    && (target.equals(source) || target.startsWith(source))) {
                throw BusinessLogicException.builder()
                        .msgKey("file.operation_target_invalid")
                        .msg("Target directory cannot be inside source directory: " + sourceStr)
                        .build();
            }
        }
    }

    /**
     * COPY/MOVE 前置检查：目标盘可用空间须容纳本次操作总字节数，不足则整批拒绝。
     * 目标目录已校验存在；MOVE 同盘 rename 实际不占空间，此检查对同盘移动属保守拒绝；
     * 跨盘不足时不再等执行期逐文件失败。
     */
    private void checkTargetDiskSpace(String targetPath, long requiredBytes) {
        File dir = Paths.get(targetPath).toFile();
        long usableSpace = dir.getUsableSpace();
        if (usableSpace < requiredBytes) {
            throw BusinessLogicException.builder()
                    .msgKey("file.operation_disk_space_insufficient")
                    .msg("Not enough disk space: required " + requiredBytes + " bytes, available " + usableSpace)
                    .build();
        }
    }

    private Path normalizeExistingPath(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw pathInvalidException(raw);
        }
        try {
            Path path = FileOperationUtils.canonicalizePath(raw);
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                throw BusinessLogicException.builder()
                        .msgKey("file.not_found")
                        .msg("Path not found: " + raw)
                        .build();
            }
            return path;
        } catch (InvalidPathException e) {
            throw BusinessLogicException.builder()
                    .msgKey("file.operation_path_invalid")
                    .msg("Invalid path: " + raw)
                    .build();
        }
    }

    private void executeOperationTask(FileOperationRequest request, FileOperationProgress progress) {
        String operationId = progress.getOperationId();
        try {
            for (String pathStr : request.getPathList()) {
                if (progress.isCancelled()) {
                    break;
                }
                Path path = Paths.get(pathStr);
                progress.setCurrentPath(path.toString());
                progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
                operationCache.getIfPresent(operationId);
                processTopLevelItem(path, request, progress);
                operationCache.getIfPresent(operationId);
            }
            if (!progress.isCancelled()) {
                progress.markCompleted();
            }
        } catch (Exception e) {
            if (!progress.isCancelled()) {
                LOGGER.error("File operation task failed, operationId={}", operationId, e);
                progress.markFailed(FileOperationUtils.mapErrorReason(e));
            }
        } finally {
            operationCache.getIfPresent(operationId);
            fileLockService.release(request);
        }
    }

    private void processTopLevelItem(Path path, FileOperationRequest request, FileOperationProgress progress) {
        if (progress.isCancelled()) {
            return;
        }
        try {
            if (request.getOperation() == FileOperationEnum.DELETE) {
                deleteTree(path, progress);
                return;
            }
            Path fileName = path.getFileName();
            if (fileName == null) {
                progress.getFailedCount().incrementAndGet();
                progress.getFailedReasonCounters().computeIfAbsent(
                        "file.operation_path_invalid", k -> new AtomicLong()).incrementAndGet();
                progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
                return;
            }
            Path target = Paths.get(request.getTargetPath()).resolve(fileName.toString());
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                processDirectory(path, target, request, progress);
            } else {
                processFile(path, target, request, progress);
            }
        } catch (Exception e) {
            LOGGER.warn("Process top level item failed: {}", path, e);
            String reasonKey = FileOperationUtils.mapErrorReason(e);
            progress.getFailedCount().incrementAndGet();
            progress.getFailedReasonCounters().computeIfAbsent(
                    reasonKey, k -> new AtomicLong()).incrementAndGet();
            progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
        }
    }

    private void processDirectory(Path source, Path target, FileOperationRequest request,
                                  FileOperationProgress progress) {
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            TreeStats stats = FileOperationUtils.scanTree(source, true, -1,
                    FileOperationConstants.MAX_TOTAL_COUNT);
            progress.getSkipCount().addAndGet(stats.getCount());
            progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
            return;
        }
        if (request.getOperation() == FileOperationEnum.COPY) {
            transferDirectoryTree(source, target, request, progress, false);
            return;
        }
        if (FileOperationUtils.isCrossDeviceMove(source, target)) {
            // 跨盘移动目录：直接递归复制 + 删除
            transferDirectoryTree(source, target, request, progress, true);
            return;
        }
        TreeStats stats = FileOperationUtils.scanTree(source, true, -1,
                FileOperationConstants.MAX_TOTAL_COUNT);
        if (source.toFile().renameTo(target.toFile())) {
            progress.getSuccessCount().addAndGet(stats.getCount());
            long transferred = progress.getTransferredBytesLength().addAndGet(stats.getBytes());
            long now = System.currentTimeMillis();
            progress.getPreviousTransferredBytesLength().set(transferred);
            progress.getPreviousTimeInMillis().set(now);
            progress.getCurrentTimeInMillis().set(now);
        } else {
            // 预检测未识别跨盘或重命名失败：退化为递归复制+删除
            transferDirectoryTree(source, target, request, progress, true);
        }
    }

    private void processFile(Path source, Path target, FileOperationRequest request, FileOperationProgress progress) {
        if (progress.isCancelled()) {
            return;
        }
        long fileStartBytes = progress.getTransferredBytesLength().get();
        long startedAt = System.currentTimeMillis();
        progress.getPreviousTransferredBytesLength().set(fileStartBytes);
        progress.getPreviousTimeInMillis().set(startedAt);
        progress.getCurrentTimeInMillis().set(startedAt);
        try {
            progress.setCurrentPath(source.toString());
            BiFunction<Throwable, Long, Boolean> progressCallback = (throwable, delta) -> {
                if (throwable != null) {
                    progress.getTransferredBytesLength().set(fileStartBytes);
                } else if (delta != null && delta > 0) {
                    progress.getTransferredBytesLength().addAndGet(delta);
                }
                progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
                operationCache.getIfPresent(progress.getOperationId());
                return !progress.isCancelled();
            };
            CoreFileOperationService.ItemResult result = request.getOperation() == FileOperationEnum.COPY
                    ? coreFileOperationService.copyFile(source.toString(), target.toString(), progressCallback)
                    : coreFileOperationService.moveFile(source.toString(), target.toString(), progressCallback);
            operationCache.getIfPresent(progress.getOperationId());
            if (result == CoreFileOperationService.ItemResult.SKIP) {
                progress.getSkipCount().incrementAndGet();
            } else if (result == CoreFileOperationService.ItemResult.CANCELLED) {
                progress.getTransferredBytesLength().set(fileStartBytes);
                return;
            } else {
                progress.getSuccessCount().incrementAndGet();
            }
            progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
        } catch (Exception e) {
            progress.getTransferredBytesLength().set(fileStartBytes);
            if (!progress.isCancelled()) {
                LOGGER.warn("Process file failed: {}", source, e);
                String reasonKey = FileOperationUtils.mapErrorReason(e);
                progress.getFailedCount().incrementAndGet();
                progress.getFailedReasonCounters().computeIfAbsent(
                        reasonKey, k -> new AtomicLong()).incrementAndGet();
                progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
            }
        }
    }

    private void transferDirectoryTree(Path source, Path target, FileOperationRequest request,
                                       FileOperationProgress progress, boolean move) {
        if (progress.isCancelled()) {
            return;
        }
        try {
            FileUtil.mkdir(target.toString());
            if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                progress.getFailedCount().incrementAndGet();
                progress.getFailedReasonCounters().computeIfAbsent(
                        "file.io_error", k -> new AtomicLong()).incrementAndGet();
                progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
                return;
            }
            if (!move) {
                progress.getSuccessCount().incrementAndGet();
                progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
            }
            operationCache.getIfPresent(progress.getOperationId());
            File[] children = source.toFile().listFiles();
            if (children != null) {
                for (File child : children) {
                    if (progress.isCancelled()) {
                        return;
                    }
                    Path childTarget = target.resolve(child.getName());
                    if (Files.isDirectory(child.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        transferDirectoryTree(child.toPath(), childTarget, request, progress, move);
                    } else {
                        processFile(child.toPath(), childTarget, request, progress);
                    }
                }
            }
            if (move) {
                // 只删除空目录：SKIP/失败场景下源目录可能仍有内容；删除成功才计入目录成功
                try {
                    Files.delete(source);
                    progress.getSuccessCount().incrementAndGet();
                    progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
                } catch (DirectoryNotEmptyException e) {
                    progress.getFailedCount().incrementAndGet();
                    progress.getFailedReasonCounters().computeIfAbsent(
                            "file.dir_not_empty", k -> new AtomicLong()).incrementAndGet();
                    progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
                } catch (IOException e) {
                    String reasonKey = FileOperationUtils.mapErrorReason(e);
                    progress.getFailedCount().incrementAndGet();
                    progress.getFailedReasonCounters().computeIfAbsent(
                            reasonKey, k -> new AtomicLong()).incrementAndGet();
                    progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
                }
            }
        } catch (Exception e) {
            LOGGER.warn("{} directory failed: {}", move ? "Move" : "Copy", source, e);
            String reasonKey = FileOperationUtils.mapErrorReason(e);
            progress.getFailedCount().incrementAndGet();
            progress.getFailedReasonCounters().computeIfAbsent(
                    reasonKey, k -> new AtomicLong()).incrementAndGet();
            progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
        }
    }

    private void deleteTree(Path path, FileOperationProgress progress) {
        if (progress.isCancelled()) {
            return;
        }
        try {
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                File[] children = path.toFile().listFiles();
                if (children != null) {
                    for (File child : children) {
                        deleteTree(child.toPath(), progress);
                    }
                }
            }
            // Files.delete 删除符号链接本身，不会跟随链接
            if (Files.deleteIfExists(path)) {
                progress.getSuccessCount().incrementAndGet();
                progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
            } else {
                progress.getFailedCount().incrementAndGet();
                progress.getFailedReasonCounters().computeIfAbsent(
                        "file.not_found", k -> new AtomicLong()).incrementAndGet();
                progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
            }
        } catch (DirectoryNotEmptyException e) {
            progress.getFailedCount().incrementAndGet();
            progress.getFailedReasonCounters().computeIfAbsent(
                    "file.dir_not_empty", k -> new AtomicLong()).incrementAndGet();
            progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
        } catch (Exception e) {
            LOGGER.warn("Delete path failed: {}", path, e);
            String reasonKey = FileOperationUtils.mapErrorReason(e);
            progress.getFailedCount().incrementAndGet();
            progress.getFailedReasonCounters().computeIfAbsent(
                    reasonKey, k -> new AtomicLong()).incrementAndGet();
            progress.getCurrentTimeInMillis().set(System.currentTimeMillis());
        }
        operationCache.getIfPresent(progress.getOperationId());
    }
}
