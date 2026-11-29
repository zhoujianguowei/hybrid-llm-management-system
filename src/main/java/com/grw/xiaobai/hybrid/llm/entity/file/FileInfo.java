package com.grw.xiaobai.hybrid.llm.entity.file;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import lombok.Data;

@Data
public class FileInfo {
    private String name;
    private String path;
    private Boolean isDirectory;
    private Long size;
    private String type;
    private String mimeType;
    private Long lastModified;
    private Integer filePermission;

    /**
     * 扩展名（小写，不含点）-> MIME 类型。
     * 旧实现只有 28 条 endsWith 分支，markdown/csv/log/yaml/源码/webfont/office 等全部退化成
     * application/octet-stream，前端 isPreviewable 判不出 text/*，导致点开 .md 只会提示"不支持预览"。
     * 新增条目遵循两条约定：
     * 1. 浏览器能直接渲染的类型（图片/音视频/pdf/纯文本）给浏览器认识的写法，让预览与分段下载可用；
     * 2. 源码统一用 text/x-<语言>：仍以 text/ 开头所以按文本预览，同时让 getFileType 落到 code 以显示代码图标。
     * 注意 .ts 在 TypeScript 与 MPEG-TS 之间有歧义，这里取 TypeScript（文件管理场景更常见，且浏览器本就放不了 MP2T）。
     */
    private static final Map<String, String> MIME_TYPES;
    /**
     * 没有扩展名、但按整文件名就能认出来的常见文本文件（README/LICENSE/Dockerfile 这类）。
     */
    private static final Map<String, String> NAME_TYPES;
    /**
     * 归档 / 文档 / 表格 / 演示 / 字体：getFileType 靠它们把 application/* 与 font/* 归成
     * archive、document、spreadsheet、presentation、font，前端按 type 上不同图标与颜色。
     */
    private static final Set<String> ARCHIVE_TYPES;
    private static final Set<String> SPREADSHEET_TYPES;
    private static final Set<String> PRESENTATION_TYPES;
    private static final Set<String> DOCUMENT_TYPES;

    static {
        Map<String, String> names = new HashMap<>();
        names.put("readme", "text/plain");
        names.put("license", "text/plain");
        names.put("copying", "text/plain");
        names.put("changelog", "text/plain");
        names.put("authors", "text/plain");
        names.put("notice", "text/plain");
        names.put("contributing", "text/plain");
        names.put("dockerfile", "text/plain");
        names.put("makefile", "text/plain");
        names.put("gradlew", "text/plain");
        NAME_TYPES = Collections.unmodifiableMap(names);
    }

    static {
        Map<String, String> types = new HashMap<>();
        // images
        types.put("jpg", "image/jpeg");
        types.put("jpeg", "image/jpeg");
        types.put("png", "image/png");
        types.put("gif", "image/gif");
        types.put("webp", "image/webp");
        types.put("bmp", "image/bmp");
        types.put("svg", "image/svg+xml");
        types.put("ico", "image/vnd.microsoft.icon");
        types.put("tif", "image/tiff");
        types.put("tiff", "image/tiff");
        types.put("heic", "image/heic");
        types.put("heif", "image/heif");
        types.put("avif", "image/avif");
        // videos
        types.put("mp4", "video/mp4");
        types.put("m4v", "video/mp4");
        types.put("avi", "video/x-msvideo");
        types.put("mkv", "video/x-matroska");
        types.put("webm", "video/webm");
        types.put("mov", "video/quicktime");
        types.put("mpg", "video/mpeg");
        types.put("mpeg", "video/mpeg");
        types.put("3gp", "video/3gpp");
        types.put("3gpp", "video/3gpp");
        types.put("flv", "video/x-flv");
        types.put("wmv", "video/x-ms-wmv");
        // audios
        types.put("mp3", "audio/mpeg");
        types.put("wav", "audio/wav");
        types.put("flac", "audio/flac");
        types.put("aac", "audio/aac");
        types.put("ogg", "audio/ogg");
        types.put("oga", "audio/ogg");
        types.put("opus", "audio/ogg");
        types.put("m4a", "audio/mp4");
        types.put("m4b", "audio/mp4");
        types.put("aif", "audio/aiff");
        types.put("aiff", "audio/aiff");
        types.put("amr", "audio/amr");
        // plain text / configs / logs
        types.put("txt", "text/plain");
        types.put("text", "text/plain");
        types.put("log", "text/plain");
        types.put("csv", "text/csv");
        types.put("tsv", "text/tab-separated-values");
        types.put("md", "text/markdown");
        types.put("markdown", "text/markdown");
        types.put("mdown", "text/markdown");
        types.put("markdn", "text/markdown");
        types.put("yaml", "text/yaml");
        types.put("yml", "text/yaml");
        types.put("toml", "text/plain");
        types.put("ini", "text/plain");
        types.put("conf", "text/plain");
        types.put("cfg", "text/plain");
        types.put("properties", "text/plain");
        types.put("env", "text/plain");
        types.put("gitignore", "text/plain");
        types.put("gitattributes", "text/plain");
        types.put("srt", "text/plain");
        types.put("vtt", "text/vtt");
        types.put("patch", "text/plain");
        types.put("diff", "text/plain");
        types.put("bat", "text/plain");
        types.put("cmd", "text/plain");
        types.put("sh", "text/plain");
        types.put("bash", "text/plain");
        types.put("zsh", "text/plain");
        types.put("fish", "text/plain");
        types.put("ps1", "text/plain");
        types.put("html", "text/html");
        types.put("htm", "text/html");
        types.put("css", "text/css");
        types.put("scss", "text/x-scss");
        types.put("less", "text/x-less");
        types.put("json", "application/json");
        types.put("xml", "application/xml");
        // source code
        types.put("js", "text/x-javascript");
        types.put("mjs", "text/x-javascript");
        types.put("cjs", "text/x-javascript");
        types.put("jsx", "text/x-jsx");
        types.put("ts", "text/x-typescript");
        types.put("tsx", "text/x-typescript");
        types.put("vue", "text/x-vue");
        types.put("py", "text/x-python");
        types.put("java", "text/x-java-source");
        types.put("gradle", "text/x-groovy");
        types.put("groovy", "text/x-groovy");
        types.put("kt", "text/x-kotlin");
        types.put("kts", "text/x-kotlin");
        types.put("scala", "text/x-scala");
        types.put("go", "text/x-go");
        types.put("rs", "text/x-rust");
        types.put("c", "text/x-c");
        types.put("h", "text/x-c");
        types.put("cc", "text/x-c++src");
        types.put("cpp", "text/x-c++src");
        types.put("cxx", "text/x-c++src");
        types.put("hpp", "text/x-c++src");
        types.put("m", "text/x-objective-c");
        types.put("mm", "text/x-objective-c");
        types.put("swift", "text/x-swift");
        types.put("rb", "text/x-ruby");
        types.put("php", "text/x-php");
        types.put("pl", "text/x-perl");
        types.put("pm", "text/x-perl");
        types.put("lua", "text/x-lua");
        types.put("sql", "text/x-sql");
        types.put("proto", "text/x-protobuf");
        types.put("cmake", "text/x-cmake");
        types.put("r", "text/x-rsrc");
        types.put("vim", "text/x-vim");
        types.put("tex", "text/x-tex");
        // archives
        types.put("zip", "application/zip");
        types.put("tar", "application/x-tar");
        types.put("gz", "application/gzip");
        types.put("tgz", "application/gzip");
        types.put("bz2", "application/x-bzip2");
        types.put("xz", "application/x-xz");
        types.put("zst", "application/zstd");
        types.put("7z", "application/x-7z-compressed");
        types.put("rar", "application/x-rar-compressed");
        types.put("jar", "application/java-archive");
        // documents
        types.put("pdf", "application/pdf");
        types.put("doc", "application/msword");
        types.put("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        types.put("xls", "application/vnd.ms-excel");
        types.put("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        types.put("ppt", "application/vnd.ms-powerpoint");
        types.put("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation");
        types.put("odt", "application/vnd.oasis.opendocument.text");
        types.put("ods", "application/vnd.oasis.opendocument.spreadsheet");
        types.put("odp", "application/vnd.oasis.opendocument.presentation");
        types.put("epub", "application/epub+zip");
        // web fonts
        types.put("woff", "font/woff");
        types.put("woff2", "font/woff2");
        types.put("ttf", "font/ttf");
        types.put("otf", "font/otf");
        types.put("eot", "application/vnd.ms-fontobject");
        // misc
        types.put("wasm", "application/wasm");
        types.put("apk", "application/vnd.android.package-archive");
        MIME_TYPES = Collections.unmodifiableMap(types);
        Set<String> archives = new HashSet<>();
        archives.add("application/zip");
        archives.add("application/x-tar");
        archives.add("application/gzip");
        archives.add("application/x-bzip2");
        archives.add("application/x-xz");
        archives.add("application/zstd");
        archives.add("application/x-7z-compressed");
        archives.add("application/x-rar-compressed");
        archives.add("application/java-archive");
        ARCHIVE_TYPES = Collections.unmodifiableSet(archives);
        Set<String> spreadsheets = new HashSet<>();
        spreadsheets.add("application/vnd.ms-excel");
        spreadsheets.add("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        spreadsheets.add("application/vnd.oasis.opendocument.spreadsheet");
        SPREADSHEET_TYPES = Collections.unmodifiableSet(spreadsheets);
        Set<String> presentations = new HashSet<>();
        presentations.add("application/vnd.ms-powerpoint");
        presentations.add("application/vnd.openxmlformats-officedocument.presentationml.presentation");
        presentations.add("application/vnd.oasis.opendocument.presentation");
        PRESENTATION_TYPES = Collections.unmodifiableSet(presentations);
        Set<String> documents = new HashSet<>();
        documents.add("application/msword");
        documents.add("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        documents.add("application/vnd.oasis.opendocument.text");
        documents.add("application/epub+zip");
        DOCUMENT_TYPES = Collections.unmodifiableSet(documents);
    }

    public static FileInfo fromFile(File file) {
        FileInfo info = new FileInfo();
        info.setName(file.getName());
        info.setPath(file.getAbsolutePath());
        info.setIsDirectory(file.isDirectory());
        info.setLastModified(file.lastModified());
        if (!file.isDirectory()) {
            info.setSize(file.length());
            info.setMimeType(getMimeType(file));
            info.setType(getFileType(info.getMimeType()));
        }
        return info;
    }

    private static String getMimeType(File file) {
        String fileName = file.getName();
        String extension = extensionOf(fileName);
        if (extension.isEmpty()) {
            String byName = NAME_TYPES.get(fileName.toLowerCase());
            return byName != null ? byName : "application/octet-stream";
        }
        String mimeType = MIME_TYPES.get(extension);
        return mimeType != null ? mimeType : "application/octet-stream";
    }

    /**
     * 取小写扩展名。以最后一个点为准，因此 {@code .gitignore} 这类点开头的隐藏文件
     * 也能拿到 {@code gitignore} 这个键（与旧的 endsWith 判断行为一致）。
     */
    private static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase();
    }

    private static String getFileType(String mimeType) {
        if (mimeType.startsWith("image/")) return "image";
        if (mimeType.startsWith("video/")) return "video";
        if (mimeType.startsWith("audio/")) return "audio";
        if (mimeType.equals("application/pdf")) return "pdf";
        // text/x-* 是源码：仍按文本预览，但列表里显示代码图标
        if (mimeType.startsWith("text/x-")) return "code";
        if (mimeType.startsWith("text/")) return "text";
        // json/xml 预览已按文本处理（与前端 isTextPreview 一致），图标家族同样归 text，颜色不再是 unknown 灰
        if (mimeType.equals("application/json") || mimeType.equals("application/xml")) return "text";
        if (mimeType.startsWith("font/") || mimeType.equals("application/vnd.ms-fontobject")) return "font";
        if (ARCHIVE_TYPES.contains(mimeType)) return "archive";
        if (SPREADSHEET_TYPES.contains(mimeType)) return "spreadsheet";
        if (PRESENTATION_TYPES.contains(mimeType)) return "presentation";
        if (DOCUMENT_TYPES.contains(mimeType)) return "document";
        return "other";
    }
}
