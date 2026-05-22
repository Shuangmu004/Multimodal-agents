package com.lin.aiagent.orchestration.routing;

/**
 * 入口意图路由模型输出的结构化结果（仅 JSON 字段映射，不做业务判断）。
 */
public record IntentRoutingResult(String taskKind, Integer imageCountHint, double confidence, String reason) {
}
