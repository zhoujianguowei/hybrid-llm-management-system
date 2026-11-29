package com.grw.xiaobai.hybrid.llm.service.impl;

import com.grw.xiaobai.hybrid.llm.service.ThumbnailService;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.OutputStream;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;

/**
 * 图片缩略图，只用 JDK 自带 ImageIO，不引入 ffmpeg 等外部依赖（要发客户内网盒子）。
 * JDK 8 与 11 的内置解码器一致，只认 JPEG/PNG/GIF/BMP，webp/heic/svg 等格式直接判不支持，
 * 由前端回退到 /file/preview 原图（浏览器自己能画的那些格式因此仍然有图）。
 * 注意本项目运行在 JDK 8（build.gradle 锁 1.8）。
 */
@Service
public class ThumbnailServiceImpl implements ThumbnailService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ThumbnailServiceImpl.class);

    /**
     * 扩展名白名单，只为跳过明显不支持的格式；实际能否解码交给 ImageIO 嗅探，
     * 内容对不上（例如文本改名成 .jpg）时解不出来，一样按不支持处理。
     */
    private static final Set<String> THUMBNAIL_EXTENSIONS;

    static {
        Set<String> extensions = new HashSet<>();
        extensions.add("jpg");
        extensions.add("jpeg");
        extensions.add("png");
        extensions.add("gif");
        extensions.add("bmp");
        THUMBNAIL_EXTENSIONS = Collections.unmodifiableSet(extensions);
    }

    // 解码上限：给 256px 的缩略图解一张几十 MB 或几千万像素的原图是纯浪费，
    // 越线的直接退化成图标，也比把盒子内存打爆强
    private static final long MAX_SOURCE_BYTES = 20L * 1024 * 1024;
    // JPEG：解码期降采样（DCT 缩放）JDK 8 就支持，位图按 1/8 缩后很小，像素上限可以放到 40MP。
    // PNG/GIF/BMP：PNG 的降采样 JDK 9 才实现，本项目跑 JDK 8 只能全尺寸解码；GIF/BMP 从来不支持。
    // 按最坏情况（全尺寸 ARGB，4B/像素 + 少量临时）估算，16MP ≈ 64MB 封顶。
    private static final long MAX_JPEG_PIXELS = 40_000_000L;
    private static final long MAX_FULL_DECODE_PIXELS = 16_000_000L;

    private static final int DEFAULT_SIZE = 256;
    private static final int MIN_SIZE = 64;
    private static final int MAX_SIZE = 512;

    // 高于 ImageIO JPEG 编码默认质量 0.75：缩略图本身已经小，再低一点线条类图片就糊了
    private static final float JPEG_QUALITY = 0.82f;

    // 缩略图只由文件本身决定，ETag 里带了 mtime 与大小，浏览器放心缓存一周；缓存键含目标边长，改 size 不会读到旧图
    private static final String THUMBNAIL_CACHE_CONTROL = "private, max-age=604800";

    @Override
    public boolean writeThumbnail(String path, Integer size, HttpServletRequest request, HttpServletResponse response) {
        File file = new File(path);
        if (!file.isFile() || !THUMBNAIL_EXTENSIONS.contains(extensionOf(file.getName()))) {
            return false;
        }
        long fileSize = file.length();
        if (fileSize <= 0 || fileSize > MAX_SOURCE_BYTES) {
            return false;
        }
        int targetSize = size == null ? DEFAULT_SIZE : Math.max(MIN_SIZE, Math.min(MAX_SIZE, size));
        String etag = "\"" + file.lastModified() + '-' + fileSize + '-' + targetSize + '"';
        if (etag.equals(request.getHeader(HttpHeaders.IF_NONE_MATCH))) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, THUMBNAIL_CACHE_CONTROL);
            response.setHeader(HttpHeaders.ETAG, etag);
            response.setStatus(HttpServletResponse.SC_NOT_MODIFIED);
            return true;
        }
        try {
            BufferedImage source = decodeDownsampled(file, targetSize);
            if (source == null) {
                return false;
            }
            BufferedImage thumbnail = scale(source, targetSize);
            boolean hasAlpha = thumbnail.getColorModel().hasAlpha();
            // 先完整编码到内存再一次性写出：失败时响应还是干净的，调用方补 415 的 msgKey 不会被半截图片污染
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            if (hasAlpha) {
                ImageIO.write(thumbnail, "png", buffer);
            } else {
                writeJpeg(thumbnail, buffer);
            }
            byte[] bytes = buffer.toByteArray();
            if (bytes.length == 0) {
                return false;
            }
            response.setHeader(HttpHeaders.CACHE_CONTROL, THUMBNAIL_CACHE_CONTROL);
            response.setHeader(HttpHeaders.ETAG, etag);
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setContentType(hasAlpha ? "image/png" : "image/jpeg");
            response.setContentLength(bytes.length);
            response.getOutputStream().write(bytes);
            response.getOutputStream().flush();
            return true;
        } catch (Exception e) {
            LOGGER.warn("Failed to build thumbnail for {}: {}", path, e.getMessage());
            return false;
        }
    }

    /**
     * 先只读头部拿宽高，再按目标边长向解码器要 2 的幂次降采样，让它在解码阶段直接丢像素。
     * JPEG 解码器会把它映射成 DCT 缩放（JDK 8 即可用），48MP 手机照片解码后不到 1MB 位图；
     * PNG（JDK 9 起才支持）/GIF/BMP 会忽略该参数按原尺寸解码，由上面的分格式像素上限兜底。
     */
    private BufferedImage decodeDownsampled(File file, int targetSize) throws Exception {
        try (ImageInputStream input = ImageIO.createImageInputStream(file)) {
            if (input == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                long pixelLimit = "jpeg".equalsIgnoreCase(reader.getFormatName()) ? MAX_JPEG_PIXELS : MAX_FULL_DECODE_PIXELS;
                if (width <= 0 || height <= 0 || (long) width * height > pixelLimit) {
                    return null;
                }
                int subsample = 1;
                while (width / (subsample * 2) >= targetSize && height / (subsample * 2) >= targetSize) {
                    subsample *= 2;
                }
                ImageReadParam param = reader.getDefaultReadParam();
                if (subsample > 1) {
                    // JPEG 解码器会把它映射成 DCT 缩放真正省掉像素；解不了的格式（GIF/BMP）会直接忽略该参数，
                    // 退化为全尺寸解码，由上面的像素上限兜底
                    param.setSourceSubsampling(subsample, subsample, 0, 0);
                }
                return reader.read(0, param);
            } finally {
                reader.dispose();
            }
        }
    }

    private BufferedImage scale(BufferedImage source, int targetSize) {
        int width = source.getWidth();
        int height = source.getHeight();
        double ratio = Math.min(1.0, (double) targetSize / Math.max(width, height));
        int targetWidth = Math.max(1, (int) Math.round(width * ratio));
        int targetHeight = Math.max(1, (int) Math.round(height * ratio));
        int imageType = source.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        BufferedImage target = new BufferedImage(targetWidth, targetHeight, imageType);
        Graphics2D graphics = target.createGraphics();
        try {
            // 目标最长边最多 512，双线性足够；双三次看不出差别但 CPU 多花一个量级
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(source, 0, 0, targetWidth, targetHeight, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    private void writeJpeg(BufferedImage image, OutputStream out) throws Exception {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            throw new IllegalStateException("no jpeg image writer available");
        }
        ImageWriter writer = writers.next();
        try (ImageOutputStream imageOutput = ImageIO.createImageOutputStream(out)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(JPEG_QUALITY);
            writer.setOutput(imageOutput);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
    }

    private static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 || dot == fileName.length() - 1 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
