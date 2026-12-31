package com.grw.xiaobai.hybrid.llm.service.impl;

import cn.hutool.core.io.FileUtil;
import com.grw.xiaobai.hybrid.llm.constant.ErrorCodeConstants;
import com.grw.xiaobai.hybrid.llm.constant.FileTaskConstants;
import com.grw.xiaobai.hybrid.llm.entity.file.UploadTask;
import com.grw.xiaobai.hybrid.llm.service.CoreFileOperationService;
import com.grw.xiaobai.hybrid.llm.utils.FileOperationUtils;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import org.apache.commons.io.IOUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class CoreFileOperationServiceImpl implements CoreFileOperationService {
    private static final Logger LOGGER = LoggerFactory.getLogger(CoreFileOperationServiceImpl.class);

    public boolean isTerminated(String status) {
        return FileTaskConstants.STATUS_COMPLETED.equals(status)
                || FileTaskConstants.STATUS_CANCELLED.equals(status)
                || FileTaskConstants.STATUS_FAILED.equals(status);
    }

    public boolean checkDiskSpace(String path, long requiredSpace) {
        try {
            File targetDir = new File(path);
            if (!targetDir.exists()) {
                targetDir.mkdirs();
            }
            return targetDir.getFreeSpace() >= requiredSpace;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean checkFileExists(String targetPath, String fileName) {
        File targetFile = new File(targetPath, fileName);
        return targetFile.exists();
    }

    public File getTempFile(UploadTask task) {
        if (task != null && task.getTempFilePath() != null) {
            return new File(task.getTempFilePath());
        }
        return null;
    }

    public void writeChunkToFile(File tempFile, long offset, InputStream inputStream) throws IOException {
        LOGGER.info("writeChunkToFile - file: {}, offset: {}", tempFile.getAbsolutePath(), offset);
        try (RandomAccessFile raf = new RandomAccessFile(tempFile, "rw")) {
            if (raf.length() < offset) {
                raf.setLength(offset);
            }
            raf.seek(offset);
            long copied = IOUtils.copy(inputStream, java.nio.channels.Channels.newOutputStream(raf.getChannel()));
            LOGGER.info("writeChunkToFile - copied: {} bytes, file length after write: {}", copied, raf.length());
        }
    }

    public void initTempFile(File tempFile, long totalSize) throws IOException {
        if (tempFile.getParentFile() != null) {
            tempFile.getParentFile().mkdirs();
        }
        try (RandomAccessFile raf = new RandomAccessFile(tempFile, "rw")) {
            raf.setLength(totalSize);
        }
    }

    public void deleteTempFile(String tempFilePath) {
        if (tempFilePath != null) {
            File tempFile = new File(tempFilePath);
            if (tempFile.exists()) {
                tempFile.delete();
            }
        }
    }

    public ValidationResult validateUploadTask(UploadTask task, String username) {
        if (task == null) {
            return ValidationResult.fail(ErrorCodeConstants.NOT_FOUND, "upload.task_not_found", "Upload task not found");
        }
        if (!username.equals(task.getUsername())) {
            return ValidationResult.fail(ErrorCodeConstants.FORBIDDEN, "upload.user_mismatch", "User mismatch");
        }
        return ValidationResult.success(task);
    }

    @Override
    public ItemResult copyFile(String sourcePath, String targetPath) throws IOException {
        Path target = validateSourceAndTarget(sourcePath, targetPath);
        if (target == null) {
            return ItemResult.SKIP;
        }
        Path source = Paths.get(sourcePath);
        if (Files.isSymbolicLink(source)) {
            // 符号链接只复制链接本身，不复制链接指向的内容
            Path linkTarget = Files.readSymbolicLink(source);
            try {
                Files.createSymbolicLink(target, linkTarget);
            } catch (IOException | RuntimeException e) {
                try {
                    Files.deleteIfExists(target);
                } catch (IOException ignored) {
                }
                throw e;
            }
            return ItemResult.SUCCESS;
        }
        File sourceFile = new File(sourcePath);
        File targetFile = target.toFile();
        try {
            FileUtil.copy(sourceFile, targetFile, true);
        } catch (RuntimeException e) {
            // 清理写了一半的文件后原样抛出
            targetFile.delete();
            throw e;
        }
        // hutool 的 copy 不保留 mtime，手动恢复
        targetFile.setLastModified(sourceFile.lastModified());
        return ItemResult.SUCCESS;
    }

    @Override
    public ItemResult moveFile(String sourcePath, String targetPath) throws IOException {
        Path target = validateSourceAndTarget(sourcePath, targetPath);
        if (target == null) {
            return ItemResult.SKIP;
        }
        Path source = Paths.get(sourcePath);
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicEx) {
            if (!FileOperationUtils.isCrossDeviceMoveError(atomicEx)) {
                throw atomicEx;
            }
            // 跨设备：复制+删除兜底
            ItemResult copyResult = copyFile(sourcePath, target.toString());
            if (copyResult == ItemResult.SUCCESS) {
                Files.delete(source);
            }
            return copyResult;
        }
        return ItemResult.SUCCESS;
    }

    /**
     * 复制/移动公共预检：源不存在或不是普通文件/符号链接抛 NoSuchFileException；
     * 源等于目标或目标已存在（含失效符号链接）返回 null（调用方据此返回 SKIP）；否则建好父目录并返回目标路径。
     */
    private Path validateSourceAndTarget(String sourcePath, String targetPath) throws IOException {
        Path source = Paths.get(sourcePath);
        Path target = Paths.get(targetPath);
        BasicFileAttributes attrs = FileOperationUtils.readAttributesNoFollow(source);
        if (attrs == null || (!attrs.isRegularFile() && !attrs.isSymbolicLink())) {
            throw new NoSuchFileException(sourcePath);
        }
        if (source.toAbsolutePath().normalize().equals(target.toAbsolutePath().normalize())
                || Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        File parent = target.toFile().getParentFile();
        if (parent != null) {
            FileUtil.mkdir(parent);
            if (!Files.isDirectory(parent.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Cannot create target parent directory: " + parent);
            }
        }
        return target;
    }
}
