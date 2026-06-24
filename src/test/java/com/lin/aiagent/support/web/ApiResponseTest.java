package com.lin.aiagent.support.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link ApiResponse} 基线单元测试：不依赖 Spring 上下文与外部服务，{@code mvn test} 默认执行。
 */
class ApiResponseTest {

    @Test
    void okWrapsDataWithSuccessCode() {
        ApiResponse<String> r = ApiResponse.ok("hi");
        assertEquals(ApiCode.SUCCESS, r.code());
        assertEquals("hi", r.data());
        assertTrue(r.isSuccess());
    }

    @Test
    void okWithoutDataHasNullData() {
        ApiResponse<String> r = ApiResponse.ok();
        assertEquals(ApiCode.SUCCESS, r.code());
        assertNull(r.data());
    }

    @Test
    void failHasNoDataAndIsNotSuccess() {
        ApiResponse<String> r = ApiResponse.fail(ApiCode.INTERNAL_ERROR, "boom");
        assertEquals(ApiCode.INTERNAL_ERROR, r.code());
        assertEquals("boom", r.message());
        assertNull(r.data());
        assertFalse(r.isSuccess());
    }

    @Test
    void badRequestUsesBadRequestCode() {
        ApiResponse<Void> r = ApiResponse.badRequest("bad");
        assertEquals(ApiCode.BAD_REQUEST, r.code());
        assertEquals("bad", r.message());
        assertFalse(r.isSuccess());
    }
}
