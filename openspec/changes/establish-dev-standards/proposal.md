## Why

本项目（Spring Boot 3.4.4 / WebFlux / Java 21 / Spring AI）此前主要由 AI 辅助逐步开发，缺乏统一的工程基线与开发约定：没有 README、零单元测试、无代码格式化/静态检查；接口返回形态不统一（裸 `String`、`ResponseEntity<Map>`、`Flux` 混用），无全局异常处理；依赖注入与 HTTP 客户端写法三种并存。这些问题导致协作与维护成本高、回归风险大。本次变更建立可执行、可校验的开发规范，作为后续所有改动的契约基线。

## What Changes

- 新增项目级**工程基线**：根目录 `README.md`、`.editorconfig`、Spotless 代码格式化插件（含 import 顺序、缩进统一）、可选的静态检查；约定测试目录结构与最小测试基线。
- 新增统一的 **API 返回契约**：定义 `ApiResponse<T>` 统一封装（`code`/`message`/`data`），所有非流式 HTTP 接口统一返回该结构；流式（SSE）接口保留 `Flux`/`ServerSentEvent` 但约定统一的错误事件格式。
- 新增 WebFlux **全局异常处理**：统一的 `ErrorWebExceptionHandler`（或 `@RestControllerAdvice`），所有未捕获异常返回统一 JSON 错误体，禁止裸 `printStackTrace`。
- 新增**代码约定规范**：统一构造器注入（`@RequiredArgsConstructor`，移除 `@Resource`/`@Autowired` 混用）、统一日志规范（`@Slf4j` + `[模块]` 前缀、敏感内容不在 INFO 级别全量打印）、统一 HTTP 客户端选型（WebFlux 下优先 `WebClient`）。

> 说明：本次变更聚焦"规范的定义与最小落地（基线设施）"。大规模重构（拆分巨型类、清理死代码、Prompt 集中化）将作为后续独立 change 按规范推进，本提案不包含 **BREAKING** 行为变更。

## Capabilities

### New Capabilities
- `engineering-baseline`: 项目工程基线——README、`.editorconfig`、Spotless 格式化、静态检查与测试目录约定。
- `api-response-contract`: HTTP 接口的统一返回封装与全局异常处理（含流式接口错误事件约定）。
- `code-conventions`: 依赖注入、日志、HTTP 客户端等代码层面的统一约定。

### Modified Capabilities
<!-- 无：openspec/specs/ 当前为空，本次均为新增能力。 -->

## Impact

- **新增文件**：`README.md`、`.editorconfig`、`config/checkstyle`（如启用）、`src/main/java/.../support/web/ApiResponse.java`、`GlobalErrorWebExceptionHandler.java`、`src/test/...` 基线测试。
- **构建**：`pom.xml` 新增 `spotless-maven-plugin`（及可选 checkstyle 插件）；CI/本地通过 `mvn spotless:check` 校验。
- **现有代码**：Controller 返回类型与注入注解将按规范逐步调整（在后续 change 中执行，本提案仅建立约定与基线设施，不强制一次性改写全部存量代码）。
- **依赖**：不引入运行期新依赖；仅新增构建期插件。
- **风险**：低。基线设施为增量添加；存量代码的合规改造分阶段进行，避免一次性大改。
