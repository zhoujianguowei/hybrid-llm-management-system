package com.grw.xiaobai.hybrid.llm.service;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

public interface ThumbnailService {

    /**
     * 为图片生成缩略图并写入响应：原图带透明通道输出 PNG，否则输出 JPEG。
     * 请求的 If-None-Match 与当前文件一致（mtime + 大小 + 目标边长）时直接回 304。
     *
     * @param size 目标边长像素，null 取默认值，实现自己钳制到允许范围
     * @return false 表示文件不是可生成缩略图的格式、超出解码上限或解码失败，且没有向响应写出任何字节，
     *         由调用方自行输出错误；true 表示响应已写好（含 304）
     */
    boolean writeThumbnail(String path, Integer size, HttpServletRequest request, HttpServletResponse response);
}
