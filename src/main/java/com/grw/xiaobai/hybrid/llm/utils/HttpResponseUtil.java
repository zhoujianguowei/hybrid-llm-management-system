package com.grw.xiaobai.hybrid.llm.utils;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.servlet.http.HttpServletResponse;

/**
 * 写 HttpServletResponse 的公共逻辑。
 */
public class HttpResponseUtil {

    private static final Logger LOGGER = LoggerFactory.getLogger(HttpResponseUtil.class);

    private static final String CACHE_CONTROL_HEADER = "Cache-Control";

    private static final String NO_STORE = "no-store";

    private static final String PLAIN_TEXT_TYPE = "text/plain;charset=UTF-8";

    private HttpResponseUtil() {
    }

    /**
     * 往当前请求的响应写出 msgKey。切面拿不到 HttpServletResponse 形参时用这个重载。
     */
    public static void writeMsgKey(int status, String msgKey) {
        writeMsgKey(currentResponse(), status, msgKey);
    }

    /**
     * 往指定响应写出 msgKey。响应为 null（非请求线程）或已提交时什么都不做，
     * 已提交的响应再写正文只会被容器忽略或抛异常。
     */
    public static void writeMsgKey(HttpServletResponse response, int status, String msgKey) {
        if (response == null || response.isCommitted()) {
            return;
        }
        try {
            // resetBuffer 而不是 reset：只丢掉已缓冲的正文，保留过滤器写好的 CORS 等响应头，
            // 否则跨源调用方拿到的是一个"看起来像网络故障"的 CORS 错误，连正文都收不到
            response.resetBuffer();
            response.setStatus(status);
            response.setContentType(PLAIN_TEXT_TYPE);
            response.setCharacterEncoding("UTF-8");
            response.setHeader(CACHE_CONTROL_HEADER, NO_STORE);
            response.getWriter().write(msgKey);
            response.getWriter().flush();
        } catch (Exception e) {
            LOGGER.warn("Failed to write msgKey {} for status {}: {}", msgKey, status, e.getMessage());
        }
    }

    /**
     * 只设置当前请求的响应状态（正常走 ResultModel、由前端渲染 msgKey 的分支用）。
     */
    public static void setStatus(int status) {
        HttpServletResponse response = currentResponse();
        if (response != null) {
            response.setStatus(status);
        }
    }

    private static HttpServletResponse currentResponse() {
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        return attributes == null ? null : attributes.getResponse();
    }
}
