## Context

项目为 Spring Boot 3.4.4 / WebFlux / Java 21 / Spring AI 后端，配合独立 Vue 3 前端（`web/`）。当前由 AI 辅助迭代而成，存在三类不规范：缺工程基线（无 README/测试/格式化）、缺统一约定（返回与异常处理不一致）、有重构残留。本设计聚焦"如何落地规范的最小基线设施"，为后续重构提供契约与工具支撑。

关键现状约束（已核对源码）：

- 接口返回形态各异：`OssController` 返回 `Mono<ResponseEntity<Map<String,String>>>` 且自行 try-catch 拼 `{"error": ...}`；`ChatHistoryController` 返回裸 `Mono<List<...>>`；`HealthController` 返回裸 `String`。
- WebFlux 全局 CORS 已由 `WebFluxConfig#corsWebFilter` 统一处理，但部分 Controller 仍重复 `@CrossOrigin`（如 `ChatHistoryController`）。
- **前端强耦合点**：`web/src/api/client.js` 拦截器在出错时读取 `data.message || data.error || data.msg`；成功时直接读取业务字段（如 `result.uploadUrl`），即当前**没有外层包装**。引入 `ApiResponse` 信封会改变成功响应的解包路径。
- 阻塞调用普遍包在 `Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())`。
- 现有代码 Java 缩进为 **4 空格**。

## Goals / Non-Goals

**Goals:**

- 提供统一 `ApiResponse<T>` 信封与 WebFlux 全局异常处理，使非流式接口契约一致、错误可被前端统一解析。
- 引入可校验的格式化/基线设施（Spotless、`.editorconfig`、README、最小测试），让"规范"是机器可验证而非口头约定。
- 明确依赖注入、日志、HTTP 客户端的统一选型，约束新代码。

**Non-Goals:**

- 不在本次拆分巨型类（`ToolCallAgent` 1187 行等）、不清理死代码、不做 Prompt 集中化——这些是后续独立 change。
- 不引入鉴权体系（仍沿用 `X-User-Id`），仅在 Open Questions 记录。
- 不强制一次性改写全部存量 Controller；存量改造可分批，但新代码必须合规。

## Decisions

### 决策 1：`ApiResponse<T>` 形态与错误码

采用 record，置于 `support/web/ApiResponse.java`：

```java
public record ApiResponse<T>(int code, String message, T data) {
    public static <T> ApiResponse<T> ok(T data) { return new ApiResponse<>(0, "ok", data); }
    public static <T> ApiResponse<T> fail(int code, String message) { return new ApiResponse<>(code, message, null); }
}
```

- **错误码约定**：`0` = 成功；`400xx` 客户端错误；`500xx` 服务端错误。HTTP 状态码仍正确返回（如 400/500），`code` 作为更细的业务码。
- **兼容前端**：`message` 字段名与现有前端拦截器读取的 `data.message` 一致，错误路径天然兼容；成功路径前端需改为解包 `response.data.data`（见 Migration）。
- **备选**：用 `boolean success` 替代 `int code`（信息量不足，弃用）；沿用 Spring `ProblemDetail`/RFC7807（与现有前端 `message/error` 约定不一致，改造面更大，弃用）。

### 决策 2：全局异常处理用 `@RestControllerAdvice` 为主

- 注解式 Controller 抛出的异常由 `@RestControllerAdvice + @ExceptionHandler` 统一转为 `ApiResponse` 错误体并设置对应 HTTP 状态；通过 `log.error` 记录堆栈。
- 对于无法被 ControllerAdvice 覆盖的底层错误（过滤器/路由层），保留一个低优先级 `ErrorWebExceptionHandler` 兜底，输出同样的 `ApiResponse` JSON。
- **备选**：仅用 `ErrorWebExceptionHandler`（要手动处理内容协商与序列化，样板代码多）；仅用 ControllerAdvice（覆盖不到 filter 层异常）。故二者结合，以 advice 为主、handler 兜底。

### 决策 3：Spotless 采用 palantir-java-format（4 空格）

- 现有代码为 4 空格缩进，`google-java-format` 强制 2 空格会产生巨量无意义 diff；`palantir-java-format` 使用 4 空格，迁移成本最低。
- `.editorconfig` 中 Java 设为 `indent_size = 4`，与 Spotless 保持一致，避免两者打架。
- Spotless 同时启用 `removeUnusedImports` 与 `importOrder`；`spotless:check` 绑定到 `verify` 阶段。
- **备选**：google-java-format（风格统一度高但全量重排，且与 .editorconfig 冲突，弃用）。

### 决策 4：流式（SSE）错误事件约定

- 流式接口保留 `Flux<ServerSentEvent<String>>`，错误时发送一个 `event: error` 的命名事件，`data` 为 `{"code":..., "message":...}`，前端 `api/sse.js` 据此识别错误并提示，而非静默断流。
- 不强行把流式接口塞进 `ApiResponse`（流式语义不匹配）。

### 决策 5：注入/日志/HTTP 客户端

- 统一构造器注入（`@RequiredArgsConstructor`），移除 `@Resource`/`@Autowired` 字段注入。
- 日志统一 `@Slf4j` + `[模块]` 前缀；`MyLoggerAdvisor` 的完整 Prompt/回复打印降到 DEBUG。
- 出站 HTTP 统一优先 `WebClient`；存量 `RestTemplate`/`RestClient`/Hutool 调用在后续 change 收敛。

## Risks / Trade-offs

- [统一信封破坏前端成功解包] → 成功响应从直接读 `data.xxx` 变为 `data.data.xxx`。Mitigation：在 `client.js` 增加响应拦截，自动解包 `code===0` 的 `data`，前端业务代码基本无感；分支提交并联调。
- [存量 Controller 改造引入回归] → Mitigation：分批改造，先加基线测试（`@WebFluxTest`）覆盖被改接口；一次只改一组接口。
- [Spotless 首次 apply 产生大 diff] → Mitigation：将 `mvn spotless:apply` 的纯格式化提交为独立 commit，便于 review 与回滚。
- [全局异常处理吞掉原本前端依赖的特定错误形态] → Mitigation：保留 `message` 字段语义，灰度核对前端各错误提示。

## Migration Plan

1. 先落基线设施（README、`.editorconfig`、Spotless 插件），`spotless:apply` 独立提交。
2. 新增 `ApiResponse` 与全局异常处理器（仅新增，不改存量），加最小测试。
3. 按组迁移非流式 Controller（OSS → Persona → ChatHistory → File → health），每组配 `@WebFluxTest`。
4. 前端 `client.js` 增加成功响应自动解包逻辑，与后端联调。
5. 收敛注入/日志/HTTP 客户端写法。
6. 回滚策略：各步骤独立 commit；信封迁移若联调异常，可回退该 Controller 提交而不影响基线设施。

## Open Questions

- 错误码是否需要集中的 `enum ErrorCode`，还是初期用常量即可？（建议先常量，量大后再枚举化）
- 是否本次同时引入 Checkstyle，还是仅 Spotless 起步？（建议仅 Spotless，降低噪音）
- `X-User-Id` 鉴权缺失是否在本规范范围内提示并留作独立安全 change？（建议留作后续 change）
- 前端是否纳入统一格式化（Prettier/ESLint）作为本次基线的一部分？（可选，建议后续）
