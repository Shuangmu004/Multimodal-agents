package com.lin.aiagent.support;

/**
 * 平台级常量（品牌与用户默认值等），避免魔法字符串散落在各层。
 */
public final class LinAgentConstants {

    private LinAgentConstants() {
    }

    /** 未传 X-User-Id 时的兜底用户标识 */
    public static final String DEFAULT_USER_ID = "lin_default_user";
}
