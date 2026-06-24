package com.lin.aiagent.support.web;

/**
 * 统一业务返回码约定。
 *
 * <p>{@code 0} 表示成功；{@code 400xx} 为客户端错误；{@code 500xx} 为服务端错误。HTTP 状态码仍由
 * 控制器/全局异常处理器正确设置，本码作为更细粒度的业务标识。初期以常量维护，待规模增长后再枚举化。
 */
public final class ApiCode {

    /** 成功。 */
    public static final int SUCCESS = 0;

    /** 通用客户端错误（参数校验失败、非法请求等）。 */
    public static final int BAD_REQUEST = 40000;

    /** 资源不存在。 */
    public static final int NOT_FOUND = 40400;

    /** 通用服务端错误（未预期异常）。 */
    public static final int INTERNAL_ERROR = 50000;

    private ApiCode() {}
}
