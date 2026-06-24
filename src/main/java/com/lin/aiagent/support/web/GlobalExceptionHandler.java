package com.lin.aiagent.support.web;

import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebInputException;

/**
 * 全局异常处理：将注解式控制器抛出的未捕获异常统一转换为 {@link ApiResponse} 错误体，
 * 并通过 SLF4J 记录。控制器内不应再自行拼装错误响应或调用 {@code printStackTrace()}。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 参数非法（业务主动抛出 IllegalArgumentException 视为客户端错误）。 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Void>> handleIllegalArgument(IllegalArgumentException ex) {
        log.warn("[GlobalExceptionHandler] bad request: {}", ex.getMessage());
        return ResponseEntity.badRequest().body(ApiResponse.badRequest(ex.getMessage()));
    }

    /** 请求体/参数解析失败。 */
    @ExceptionHandler(ServerWebInputException.class)
    public ResponseEntity<ApiResponse<Void>> handleInput(ServerWebInputException ex) {
        log.warn("[GlobalExceptionHandler] invalid input: {}", ex.getMessage());
        return ResponseEntity.badRequest().body(ApiResponse.badRequest("请求参数不合法"));
    }

    /** 显式以 ResponseStatusException 表达的错误，沿用其 HTTP 状态。 */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> handleResponseStatus(ResponseStatusException ex) {
        int status = ex.getStatusCode().value();
        String reason = ex.getReason() != null ? ex.getReason() : "请求失败";
        log.warn("[GlobalExceptionHandler] status={} reason={}", status, reason);
        return ResponseEntity.status(status).body(ApiResponse.fail(status * 100, reason));
    }

    /** 兜底：未预期的服务端异常。 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleException(Exception ex) {
        log.error("[GlobalExceptionHandler] unhandled exception", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.fail(ApiCode.INTERNAL_ERROR, "服务器内部错误"));
    }
}
