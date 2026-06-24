## ADDED Requirements

### Requirement: 统一 API 返回封装
所有非流式 HTTP 接口 SHALL 返回统一的 `ApiResponse<T>` 结构，至少包含 `code`（业务状态码）、`message`（人类可读信息）、`data`（业务数据，可为 null）三个字段。禁止返回裸 `String`、未封装的 `Map` 或不一致的 `ResponseEntity<Map>`。

#### Scenario: 成功响应封装
- **WHEN** 一个非流式接口成功处理请求
- **THEN** 响应体 SHALL 为 `ApiResponse`，其 `code` 表示成功、`data` 携带业务数据、`message` 为成功提示

#### Scenario: 失败响应封装
- **WHEN** 一个非流式接口处理失败（业务校验失败或异常）
- **THEN** 响应体 SHALL 为 `ApiResponse`，其 `code` 表示具体错误、`message` 描述错误原因、`data` 为 null

### Requirement: 全局异常处理
WebFlux 应用 SHALL 提供统一的全局异常处理器（`ErrorWebExceptionHandler` 或等价的 `@RestControllerAdvice`），捕获未被业务代码显式处理的异常，并转换为统一的 `ApiResponse` 错误体。代码中 SHALL NOT 使用 `printStackTrace()`，异常一律通过 SLF4J 记录。

#### Scenario: 未捕获异常被统一处理
- **WHEN** 某接口抛出未被显式 catch 的异常
- **THEN** 全局异常处理器 SHALL 拦截该异常，返回统一 `ApiResponse` 错误体，并通过 `log.error` 记录堆栈

#### Scenario: 禁止裸 printStackTrace
- **WHEN** 代码审查检查异常处理路径
- **THEN** 项目中 SHALL NOT 存在 `printStackTrace()` 调用，错误信息均经 SLF4J 输出

### Requirement: 流式接口统一错误事件
流式（SSE）接口可保留 `Flux<String>` 或 `Flux<ServerSentEvent<String>>` 返回类型，但在发生错误时 SHALL 以约定的统一错误事件格式向客户端发送，便于前端一致解析。

#### Scenario: 流式过程中发生错误
- **WHEN** SSE 流在生成过程中发生错误
- **THEN** 服务端 SHALL 发送一个约定的错误事件（含错误标识与可读信息）而非直接断开且无任何提示
