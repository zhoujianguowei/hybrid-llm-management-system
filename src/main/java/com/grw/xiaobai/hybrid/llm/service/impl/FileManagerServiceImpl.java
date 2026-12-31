package com.grw.xiaobai.hybrid.llm.service.impl;

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.util.URLUtil;
import com.grw.xiaobai.hybrid.llm.constant.CacheConstants;
import com.grw.xiaobai.hybrid.llm.exception.BusinessLogicException;
import com.grw.xiaobai.hybrid.llm.entity.file.FileInfo;
import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationRequest;
import com.grw.xiaobai.hybrid.llm.entity.file.FileOperationResponse;
import com.grw.xiaobai.hybrid.llm.entity.file.FolderSummaryResponse;
import com.grw.xiaobai.hybrid.llm.manager.UserContextManager;
import com.grw.xiaobai.hybrid.llm.service.FileManagerService;
import com.grw.xiaobai.hybrid.llm.service.FileOperationService;
import com.grw.xiaobai.hybrid.llm.service.SystemService;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import javax.annotation.Resource;
import javax.servlet.http.HttpServletResponse;

import org.apache.catalina.connector.ClientAbortException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;

@Service
public class FileManagerServiceImpl implements FileManagerService {
    private static final Logger LOGGER = LoggerFactory.getLogger(FileManagerServiceImpl.class);

    @Resource
    private UserContextManager userContextManager;
    @Resource
    private SystemService systemService;
    @Resource
    private FileOperationService fileOperationService;

    @Cacheable(value = CacheConstants.MID_TIME_CACHE_NAME, key = "'rootDirectories'")
    public List<String> getRootDirectories() {
        if (systemService.isWindows()) {
            File[] roots = File.listRoots();
            List<String> result = new ArrayList<>();
            if (roots != null) {
                for (File root : roots) {
                    if (root.canRead()) {
                        result.add(root.getAbsolutePath());
                    }
                }
            }
            return result;
        } else {
            return Arrays.asList("/", System.getProperty("user.home"));
        }
    }

    public List<FileInfo> listFiles(String path) {
        File directory = new File(path);
        if (!directory.exists() || !directory.isDirectory()) {
            return null;
        }

        File[] files = directory.listFiles();
        if (files == null) {
            return new ArrayList<>();
        }

        List<FileInfo> result = new ArrayList<>();
        for (File file : files) {
            result.add(FileInfo.fromFile(file));
        }
        return result;
    }


    public List<FileInfo> listFilesAndSavePath(String path, boolean rememberPath) {
        List<FileInfo> files = listFiles(path);
        if (files != null && rememberPath) {
            userContextManager.setLastVisitedPath(path);
        }
        return files;
    }

    public List<FileInfo> listFilesAndSavePath(String path) {
        return listFilesAndSavePath(path, true);
    }

    public void clearLastVisitedFileDir() {
        userContextManager.clearLastVisitedFileDir();
    }


    public InputStream getFileInputStream(String path) throws Exception {
        File file = new File(path);
        if (!file.exists() || !file.isFile()) {
            throw new Exception("File not found: " + path);
        }
        return new FileInputStream(file);
    }

    public String getMimeType(String path) {
        File file = new File(path);
        if (!file.exists()) {
            return null;
        }
        return FileInfo.fromFile(file).getMimeType();
    }

    public boolean fileExists(String path) {
        File file = new File(path);
        return file.exists();
    }

    public boolean isFile(String path) {
        File file = new File(path);
        return file.exists() && file.isFile();
    }

    public boolean isDirectory(String path) {
        File file = new File(path);
        return file.exists() && file.isDirectory();
    }

    public long getFileSize(String path) {
        File file = new File(path);
        return file.length();
    }

    public String getFileName(String path) {
        File file = new File(path);
        return file.getName();
    }

    public boolean isMediaFile(String mimeType) {
        return mimeType != null && (mimeType.startsWith("video/") || mimeType.startsWith("audio/"));
    }

    public PreviewInfo getPreviewInfo(String path, String rangeHeader) {
        if (!isFile(path)) {
            return new PreviewInfo(path, null, 0, false, false, null);
        }

        String mimeType = getMimeType(path);
        if (mimeType == null) {
            mimeType = "application/octet-stream";
        }

        long fileSize = getFileSize(path);
        boolean isMedia = isMediaFile(mimeType);
        // 真正带了可识别的 bytes Range 才解析；否则留 null，响应侧按 200 全量出
        // （没发 Range 却回 206 会误导客户端；不认识的 range-unit 按 RFC 也必须整体忽略）
        RangeInfo rangeInfo = (rangeHeader != null && rangeHeader.startsWith("bytes="))
                ? RangeInfo.parse(rangeHeader, fileSize) : null;

        return new PreviewInfo(path, mimeType, fileSize, isMedia, true, rangeInfo);
    }

    public DownloadInfo getDownloadInfo(String path) {
        if (!fileExists(path)) {
            return new DownloadInfo(path, null, null, 0, false, false);
        }

        String fileName = getFileName(path);
        String mimeType = getMimeType(path);
        if (mimeType == null) {
            mimeType = "application/octet-stream";
        }

        long fileSize = getFileSize(path);
        boolean isDirectory = isDirectory(path);

        return new DownloadInfo(path, fileName, mimeType, fileSize, true, isDirectory);
    }

    public DownloadInfo getTaskDownloadInfo(String zipPath) {
        if (zipPath == null || !fileExists(zipPath)) {
            return null;
        }

        String fileName = getFileName(zipPath);
        long fileSize = getFileSize(zipPath);

        return new DownloadInfo(zipPath, fileName, "application/zip", fileSize, true, false);
    }


    public void writeFileToResponseWithRange(String path, PreviewInfo previewInfo, HttpServletResponse response) throws Exception {
        String mimeType = previewInfo.getMimeType();
        response.setContentType(mimeType);
        // 预览的 Content-Type 完全由文件扩展名决定，而文件是用户可上传、可写入的。
        // nosniff：扩展名与实际内容不符时（例如把 html 命名成 .jpg），浏览器也不改按 HTML/脚本解释。
        response.setHeader("X-Content-Type-Options", "nosniff");
        if (isBrowserExecutableType(mimeType)) {
            // 这类类型 inline 直出的话，任何人被诱导直接访问 /file/preview?path=... 时，
            // 脚本就跑在本系统的同源页面里（带着访问者的会话）。改成 attachment，
            // 直接导航会退化成下载；预览弹窗不受影响：图片走 <img>、文本走 fetch，两者都忽略 Content-Disposition。
            String safeName = safeDownloadFileName(FileUtil.getName(path));
            String encodedName = URLUtil.encode(safeName, StandardCharsets.UTF_8);
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    "attachment; filename=\"" + safeName + "\"; filename*=UTF-8''" + encodedName);
        } else {
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "inline");
        }

        RangeInfo rangeInfo = previewInfo.getRangeInfo();
        // 图片/PDF 与音视频一样纳入 206 路径（浏览器原生就对它们发 Range），见 PreviewInfo.isRangeAble；
        // 未带 Range（null）、无效 Range 或非 rangeable 类型都退全量 200。Accept-Ranges 由 controller 统一声明。
        if (rangeInfo == null || !rangeInfo.isValid() || !previewInfo.isRangeAble()) {
            response.setContentLengthLong(previewInfo.getFileSize());
            writeFullFile(path, response);
            return;
        }

        writeRangeContent(path, previewInfo.getFileSize(), rangeInfo, response);
    }

    /**
     * 浏览器会"执行"而不是"展示"的内容类型。html/xhtml/xml 可直接脚本，svg 在顶层文档里同样能带脚本；
     * 当前的扩展名表把源码类映射成 text/x-*（导航过去只当纯文本显示），所以 js 现在不在其中——
     * 但这里按 MIME 而不是按扩展名判断，将来表里若出现 js 的浏览器写法，也不会漏成同域脚本执行。
     */
    private boolean isBrowserExecutableType(String mimeType) {
        return "text/html".equals(mimeType)
                || "application/xhtml+xml".equals(mimeType)
                || "image/svg+xml".equals(mimeType)
                || "text/xml".equals(mimeType)
                || "application/xml".equals(mimeType)
                || "text/javascript".equals(mimeType)
                || "application/javascript".equals(mimeType)
                || "application/x-javascript".equals(mimeType);
    }

    /**
     * 放进 Content-Disposition 的文件名要去掉双引号与反斜杠，否则一个名字里带 " 的文件就能截断响应头。
     */
    private String safeDownloadFileName(String fileName) {
        if (fileName == null || fileName.trim().isEmpty()) {
            return "preview";
        }
        return fileName.replace("\"", "").replace("\\", "_");
    }

    public void setupAndWriteDownloadResponse(String path, DownloadInfo downloadInfo, boolean isDirectory, HttpServletResponse response) throws Exception {
        response.setContentType(isDirectory ? "application/zip" : downloadInfo.getMimeType());

        if (isDirectory) {
            String rawName = downloadInfo.getFileName() + ".zip";
            String encodedName = URLUtil.encode(rawName, StandardCharsets.UTF_8);
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    "attachment; filename=\"" + rawName + "\"; filename*=UTF-8''" + encodedName);
        } else {
            String rawName = downloadInfo.getFileName();
            String encodedName = URLUtil.encode(rawName, StandardCharsets.UTF_8);
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    "attachment; filename=\"" + rawName + "\"; filename*=UTF-8''" + encodedName);
            response.setContentLengthLong(downloadInfo.getFileSize());
        }

        writeFullFile(path, response);
        response.flushBuffer();
    }

    public void setupAndWriteDownloadResponseWithRange(String path, DownloadInfo downloadInfo, String renameFileName,String rangeHeader, HttpServletResponse response) throws Exception {
        response.setContentType(downloadInfo.getMimeType());
        String rawName = Optional.ofNullable(renameFileName).orElse(downloadInfo.getFileName());
        String encodedName = URLUtil.encode(rawName, StandardCharsets.UTF_8);
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"" + rawName + "\"; filename*=UTF-8''" + encodedName);
        response.setHeader("Accept-Ranges", "bytes");

        RangeInfo rangeInfo = RangeInfo.parse(rangeHeader, downloadInfo.getFileSize());

        if (rangeHeader != null && !rangeInfo.isValid()) {
            response.setStatus(HttpServletResponse.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
            response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + downloadInfo.getFileSize());
            return;
        }

        if (rangeHeader != null) {
            writeRangeContent(path, downloadInfo.getFileSize(), rangeInfo, response);
        } else {
            response.setContentLengthLong(downloadInfo.getFileSize());
            writeFullFile(path, response);
        }
        response.flushBuffer();
    }

    private void writeRangeContent(String path, long fileSize, RangeInfo rangeInfo, HttpServletResponse response) throws Exception {
        response.setStatus(HttpServletResponse.SC_PARTIAL_CONTENT);
        response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes " + rangeInfo.getStart() + "-" + rangeInfo.getEnd() + "/" + fileSize);

        long length = rangeInfo.getContentLength();
        response.setContentLengthLong(length);

        try (RandomAccessFile raf = new RandomAccessFile(path, "r");
             OutputStream os = response.getOutputStream()) {
            raf.seek(rangeInfo.getStart());
            byte[] buffer = new byte[32768];
            long pos = 0;
            while (pos < length) {
                long remaining = length - pos;
                int bytesToRead = (remaining < buffer.length) ? (int) remaining : buffer.length;
                int read = raf.read(buffer, 0, bytesToRead);
                if (read == -1) break;
                try {
                    os.write(buffer, 0, read);
                } catch (IOException e) {
                    // 4. 核心优化：捕捉客户端主动断开连接（如划走视频、滑动进度条、Glide 取消请求）
                    String msg = e.getMessage();
                    if (e instanceof ClientAbortException ||
                            (msg != null && (msg.contains("Broken pipe") || msg.contains("Connection reset")))) {
                        LOGGER.info("Client closed connection prematurely during stream transmission for path: {}", path);
                        return; // 优雅退出，不向外层抛出堆栈报错
                    }
                    throw e; // 其他真正的网络或 I/O 异常继续向上抛出
                }
                pos += read;
            }
        }
    }

    private void writeFullFile(String path, HttpServletResponse response) throws Exception {
        File file = new File(path);
        if (!file.exists() || !file.isFile()) {
            if (!response.isCommitted()) {
                response.reset();
                response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            }
            return;
        }
        try (InputStream is = new FileInputStream(file)) {
            OutputStream os = response.getOutputStream();
            byte[] buffer = new byte[32768];
            int bytesRead;
            while ((bytesRead = is.read(buffer)) != -1) {
                try {
                    os.write(buffer, 0, bytesRead);
                } catch (IOException e) {
                    String msg = e.getMessage();
                    if (e instanceof ClientAbortException ||
                            (msg != null && (msg.contains("Broken pipe") || msg.contains("Connection reset")))) {
                        LOGGER.info("Client closed connection prematurely during download for path: {}", path);
                        return;
                    }
                    throw e;
                }
            }
        }
    }

    public boolean deleteFile(String path) {
        return FileUtil.del(path);
    }

    @Override
    public boolean renameFile(String path, String renameName) {
        if (renameName.contains("..") || renameName.contains("/") || renameName.contains("\\")) {
            throw BusinessLogicException.builder().msgKey("file.rename_name_invalid").msg("Invalid file name").build();
        }
        String targetPath = FileUtil.normalize(new File(path).getParent() + "/" + renameName);
        if (new File(targetPath).exists()) {
            throw BusinessLogicException.builder().msgKey("file.rename_target_exists").msg("A file with the same name already exists").build();
        }
        try {
            // 不用 hutool rename/move：5.8.12 在 JDK8u202 上对"目标不存在"的移动实测抛 NoSuchFileException
            // （link 式无覆盖移动误报路径），Files.move 同目录即 POSIX rename(2)，原子且不覆盖（目标占用已在上面预挡）
            java.nio.file.Files.move(new File(path).toPath(), new File(targetPath).toPath());
            return new File(targetPath).exists();
        } catch (Exception e) {
            LOGGER.warn("Rename failed: {} -> {}, {}", path, renameName, e.getMessage());
            return false;
        }
    }

    @Override
    public boolean createDirectory(String path) {
        File dir = new File(path);
        if (dir.exists()) {
            return false;
        }
        FileUtil.mkdir(dir);
        return dir.exists();
    }

    @Override
    public FileOperationResponse executeOperation(FileOperationRequest request) {
        return fileOperationService.executeOperation(request);
    }

    @Override
    public List<FileOperationResponse> listOperations() {
        return fileOperationService.listOperations();
    }

    @Override
    public boolean cancelOperation(String operationId) {
        return fileOperationService.cancelOperation(operationId);
    }

    @Override
    public FolderSummaryResponse getFolderSummary(String path) {
        return fileOperationService.getFolderSummary(path);
    }
}
