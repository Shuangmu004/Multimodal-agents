package com.lin.aiagent.support.context;

/**
 * 全局用户上下文持有者。
 * 使用 InheritableThreadLocal 在当前请求线程及其子线程中存储 userId，实现用户级别隔离。
 * 注意：必须在请求结束后调用 clear() 防止内存泄漏。
 */
public class UserContextHolder {

    private static final InheritableThreadLocal<String> USER_ID_HOLDER = new InheritableThreadLocal<>();

    public static void setCurrentUserId(String userId) {
        USER_ID_HOLDER.set(userId);
    }

    public static String getCurrentUserId() {
        return USER_ID_HOLDER.get();
    }

    public static void clear() {
        USER_ID_HOLDER.remove();
    }
}

