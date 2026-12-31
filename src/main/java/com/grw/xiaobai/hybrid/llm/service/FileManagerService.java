package com.grw.xiaobai.hybrid.llm.service;

import com.grw.xiaobai.hybrid.llm.entity.file.FileInfo;
import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationRequest;
import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationResponse;
import com.grw.xiaobai.hybrid.llm.entity.file.FolderSummaryResponse;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.Getter;

import java.io.InputStream;
import java.util.List;
import javax.servlet.http.HttpServletResponse;

public interface FileManagerService {
    List<String> getRootDirectories();

    List<FileInfo> listFiles(String path);

    List<FileInfo> listFilesAndSavePath(String path, boolean rememberPath);

    List<FileInfo> listFilesAndSavePath(String path);

    void clearLastVisitedFileDir();

    InputStream getFileInputStream(String path) throws Exception;

    String getMimeType(String path);

    boolean fileExists(String path);

    boolean isFile(String path);

    boolean isDirectory(String path);

    long getFileSize(String path);

    String getFileName(String path);

    boolean isMediaFile(String mimeType);

    PreviewInfo getPreviewInfo(String path, String rangeHeader);

    DownloadInfo getDownloadInfo(String path);

    DownloadInfo getTaskDownloadInfo(String zipPath);

    void writeFileToResponseWithRange(String path, PreviewInfo previewInfo, HttpServletResponse response) throws Exception;

    void setupAndWriteDownloadResponse(String path, DownloadInfo downloadInfo, boolean isDirectory, HttpServletResponse response) throws Exception;

    void setupAndWriteDownloadResponseWithRange(String path, DownloadInfo downloadInfo,String renameFileName, String rangeHeader, HttpServletResponse response) throws Exception;

    boolean deleteFile(String path);

    boolean renameFile(String path, String newName);

    boolean createDirectory(String path);

    /**
     * 提交文件批量操作（移动/复制/剪切/删除），异步执行并返回初始进度。
     */
    FileOperationResponse executeOperation(FileOperationRequest request);

    /**
     * 当前登录用户最近的文件操作进度列表。
     */
    List<FileOperationResponse> listOperations();

    /**
     * 取消仍在执行的文件操作。
     */
    boolean cancelOperation(String operationId);

    /**
     * 文件夹递归统计：最近修改时间、文件数量、文件夹数量。
     */
    FolderSummaryResponse getFolderSummary(String path);

    @Getter
    class RangeInfo {
        private final long start;
        private final long end;
        private final long contentLength;
        private final long fileSize;
        private final boolean isValid;

        public RangeInfo(long start, long end, long contentLength, long fileSize, boolean isValid) {
            this.start = start;
            this.end = end;
            this.contentLength = contentLength;
            this.fileSize = fileSize;
            this.isValid = isValid;
        }

        /**
         * 单区间 Range（RFC 7233）：
         * - "bytes=-N" 是后缀区间=末尾 N 字节，不是前 N 字节；
         * - 显式 end 钳到最后一个字节（bytes=100-999999999 合法，取到文件尾）；
         * - start > end（如 bytes=500-100）不合法，否则 contentLength 为负；
         * - 多区间（带逗号）、语法残缺、数值溢出统一按无效，由调用方回 416 或退全量。
         */
        public static RangeInfo parse(String rangeHeader, long fileSize) {
            if (rangeHeader == null || !rangeHeader.startsWith("bytes=")) {
                return new RangeInfo(0, fileSize - 1, fileSize, fileSize, true);
            }

            String spec = rangeHeader.substring("bytes=".length()).trim();
            int dash = spec.indexOf('-');
            if (spec.isEmpty() || spec.indexOf(',') >= 0 || dash < 0) {
                return invalid(fileSize);
            }

            String startText = spec.substring(0, dash).trim();
            String endText = spec.substring(dash + 1).trim();
            try {
                long start;
                long end;
                if (startText.isEmpty()) {
                    // 后缀区间 bytes=-N
                    long suffix = Long.parseLong(endText);
                    if (suffix <= 0) {
                        return invalid(fileSize);
                    }
                    start = Math.max(0, fileSize - suffix);
                    end = fileSize - 1;
                } else {
                    start = Long.parseLong(startText);
                    if (endText.isEmpty()) {
                        end = fileSize - 1;
                    } else {
                        end = Math.min(Long.parseLong(endText), fileSize - 1);
                    }
                    if (start > end) {
                        return invalid(fileSize);
                    }
                }
                if (start >= fileSize) {
                    return invalid(fileSize);
                }
                return new RangeInfo(start, end, end - start + 1, fileSize, true);
            } catch (NumberFormatException e) {
                return invalid(fileSize);
            }
        }

        private static RangeInfo invalid(long fileSize) {
            return new RangeInfo(0, 0, 0, fileSize, false);
        }
    }

    @Data
    @AllArgsConstructor
    class PreviewInfo {
        private final String path;
        private final String mimeType;
        private final long fileSize;
        private final boolean isMedia;
        private final boolean exists;
        private final RangeInfo rangeInfo;

        /**
         * 浏览器原生就会对这三类发 Range（视频/音频拖动、图片渐进、PDF 查看器分段拉取），
         * 回 206 才符合客户端预期；其余类型（文本等）预览走 fetch 全量，维持 200。
         */
        public boolean isRangeAble() {
            return isMedia
                    || (mimeType != null && (mimeType.startsWith("image/") || "application/pdf".equals(mimeType)));
        }
    }

    @Getter
    class DownloadInfo {
        private final String path;
        private final String fileName;
        private final String mimeType;
        private final long fileSize;
        private final boolean exists;
        private final boolean isDirectory;

        public DownloadInfo(String path, String fileName, String mimeType, long fileSize, boolean exists, boolean isDirectory) {
            this.path = path;
            this.fileName = fileName;
            this.mimeType = mimeType;
            this.fileSize = fileSize;
            this.exists = exists;
            this.isDirectory = isDirectory;
        }

    }
}
