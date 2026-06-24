package com.lin.aiagent.support.web;

/**
 * 统一 API 返回封装。所有非流式 HTTP 接口均返回该结构。
 *
 * @param code    业务码，{@link ApiCode#SUCCESS} 表示成功
 * @param message 人类可读信息
 * @param data    业务数据，失败时为 {@code null}
 * @param <T>     业务数据类型
 */
public record ApiResponse<T>(int code, String message, T data) {

    /** 成功并携带数据。 */
    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(ApiCode.SUCCESS, "ok", data);
    }

    /** 成功但无数据体。 */
    public static <T> ApiResponse<T> ok() {
        return new ApiResponse<>(ApiCode.SUCCESS, "ok", null);
    }

    /** 失败，使用指定业务码与信息。 */
    public static <T> ApiResponse<T> fail(int code, String message) {
        return new ApiResponse<>(code, message, null);
    }

    /** 通用客户端错误。 */
    public static <T> ApiResponse<T> badRequest(String message) {
        return new ApiResponse<>(ApiCode.BAD_REQUEST, message, null);
    }

    public boolean isSuccess() {
        return code == ApiCode.SUCCESS;
    }
}
