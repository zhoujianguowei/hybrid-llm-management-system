package com.grw.xiaobai.hybrid.llm.utils;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;

import java.lang.annotation.Annotation;

public class AspectUtil {
    public static <T extends Annotation> T getMethodOrTypeAnnotation(ProceedingJoinPoint joinPoint, Class<T> annotationClz) {
        if (joinPoint.getSignature() instanceof MethodSignature) {
            MethodSignature methodSignature = (MethodSignature) joinPoint.getSignature();
            T annotation = methodSignature.getMethod().getAnnotation(annotationClz);
            if (annotation != null) {
                return annotation;
            }
            return methodSignature.getMethod().getDeclaringClass().getAnnotation(annotationClz);
        }
        return null;
    }

    /**
     * 被拦截的方法是否返回 void。
     * void 端点（预览、下载）自己写响应流，切面返回的 ResultModel 会被 Spring 丢弃，
     * 拒绝时必须直接往响应里写内容，否则浏览器只剩一张空白错误页。
     */
    public static boolean isVoidHandler(ProceedingJoinPoint joinPoint) {
        return joinPoint.getSignature() instanceof MethodSignature
                && ((MethodSignature) joinPoint.getSignature()).getReturnType() == void.class ||
                ((MethodSignature) joinPoint.getSignature()).getReturnType() == Void.class;
    }
}
