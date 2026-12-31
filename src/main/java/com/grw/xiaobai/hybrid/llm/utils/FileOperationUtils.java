package com.grw.xiaobai.hybrid.llm.utils;

import com.grw.xiaobai.hybrid.llm.entity.file.TreeStats;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;

/**
 * 文件操作公共工具：跨盘判断、错误原因映射、目录树扫描统计。
 */
public final class FileOperationUtils {

    private FileOperationUtils() {
    }

    public static boolean isCrossDeviceMoveError(IOException ex) {
        if (ex instanceof AtomicMoveNotSupportedException) {
            return true;
        }
        if (ex instanceof FileSystemException && ex.getMessage() != null) {
            String msg = ex.getMessage();
            return msg.contains("cross-device") || msg.contains("Invalid cross-device");
        }
        return false;
    }

    /**
     * 通过源/目标所在目录的 FileStore 预判断是否跨盘移动。
     * 无法判断（目录不存在或平台不支持）时返回 false，由 rename 失败后的跨设备异常兜底。
     */
    public static boolean isCrossDeviceMove(Path source, Path target) {
        try {
            Path sourceDir = source.toAbsolutePath().normalize().getParent();
            Path targetDir = target.toAbsolutePath().normalize().getParent();
            if (sourceDir == null || targetDir == null
                    || !Files.exists(sourceDir, LinkOption.NOFOLLOW_LINKS)
                    || !Files.exists(targetDir, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            return !Files.getFileStore(sourceDir).equals(Files.getFileStore(targetDir));
        } catch (IOException e) {
            return false;
        }
    }

    public static String mapErrorReason(Throwable t) {
        if (t instanceof java.nio.file.NoSuchFileException || t instanceof java.io.FileNotFoundException) {
            return "file.not_found";
        }
        if (t instanceof java.nio.file.AccessDeniedException || t instanceof SecurityException) {
            return "file.permission_denied";
        }
        if (t instanceof java.nio.file.FileAlreadyExistsException) {
            return "file.target_exists";
        }
        if (t instanceof java.nio.file.DirectoryNotEmptyException) {
            return "file.dir_not_empty";
        }
        if (t instanceof IOException) {
            return "file.io_error";
        }
        // hutool 等把 IOException 包装成运行时异常（cause 保留），按 cause 继续分类
        if (t.getCause() != null && t.getCause() != t) {
            return mapErrorReason(t.getCause());
        }
        return "file.operation_failed";
    }

    /**
     * 归一化路径：解析 . / .. 和绝对路径，并解析父目录中的符号链接；
     * 最后一个路径分量保持原样（若最后一段是符号链接，操作的是链接本身而非链接目标）。
     */
    public static Path canonicalizePath(String raw) {
        Path path = Paths.get(raw).toAbsolutePath().normalize();
        Path parent = path.getParent();
        Path fileName = path.getFileName();
        if (parent == null || fileName == null) {
            return path;
        }
        try {
            return parent.toRealPath().resolve(fileName);
        } catch (IOException e) {
            return path;
        }
    }

    /**
     * 读取不跟随符号链接的属性；读取失败返回 null。
     */
    public static BasicFileAttributes readAttributesNoFollow(Path path) {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 获取文件/符号链接自身的大小，不跟随符号链接。
     */
    public static long getSizeNoFollow(Path path) {
        BasicFileAttributes attrs = readAttributesNoFollow(path);
        return attrs == null ? 0L : attrs.size();
    }

    /**
     * 扫描文件/目录树并累计统计。maxDepth/maxCount 为 -1 表示不限制；
     * 达到 maxCount 时停止扫描并标记 truncated（实际数量可能已超限），深度截断不标记。
     */
    public static TreeStats scanTree(Path path, boolean includeRoot, int maxDepth, long maxCount) {
        return scanTree(path, includeRoot, maxDepth, maxCount, new long[1]);
    }

    /**
     * 扫描文件/目录树并累计统计，accumulatedCount[0] 为跨多次调用共享的累计计数，
     * 全局保证累计扫描数量不超过 maxCount（maxCount 为 -1 时不限制）。
     * 符号链接只统计链接本身，不跟随链接指向的目录。
     */
    public static TreeStats scanTree(Path path, boolean includeRoot, int maxDepth, long maxCount,
                                     long[] accumulatedCount) {
        TreeStats stats = new TreeStats();
        long[] accumulated = accumulatedCount == null ? new long[1] : accumulatedCount;
        scanTreeInternal(path, includeRoot, maxDepth, maxCount, accumulated, stats);
        return stats;
    }

    private static void scanTreeInternal(Path path, boolean includeRoot, int maxDepth, long maxCount,
                                         long[] accumulatedCount, TreeStats stats) {
        BasicFileAttributes attrs = readAttributesNoFollow(path);
        if (attrs == null) {
            return;
        }
        if (attrs.isDirectory()) {
            if (includeRoot) {
                if (!consumeCount(maxCount, accumulatedCount)) {
                    stats.setTruncated(true);
                    return;
                }
                stats.setCount(stats.getCount() + 1);
                stats.setFolderCount(stats.getFolderCount() + 1);
            }
            if (maxDepth == 0) {
                return;
            }
            File[] files = Optional.ofNullable(path.toFile().listFiles()).orElse(new File[0]);
            for (File file : files) {
                if (maxCount >= 0 && accumulatedCount[0] >= maxCount) {
                    stats.setTruncated(true);
                    break;
                }
                scanTreeInternal(file.toPath(), true, maxDepth - 1, maxCount, accumulatedCount, stats);
                if (stats.isTruncated()) {
                    break;
                }
            }
        } else {
            if (!consumeCount(maxCount, accumulatedCount)) {
                stats.setTruncated(true);
                return;
            }
            stats.setCount(stats.getCount() + 1);
            stats.setFileCount(stats.getFileCount() + 1);
            stats.setBytes(stats.getBytes() + attrs.size());
        }
    }

    private static boolean consumeCount(long maxCount, long[] accumulatedCount) {
        if (maxCount >= 0 && accumulatedCount[0] >= maxCount) {
            return false;
        }
        accumulatedCount[0]++;
        return true;
    }
}
