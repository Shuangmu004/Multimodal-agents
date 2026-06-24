## 1. 工程基线设施

- [x] 1.1 编写根目录 `README.md`：项目简介、技术栈（Spring Boot 3.4.4 / WebFlux / Java 21 / Spring AI）、本地启动步骤、必需环境变量说明（指向 `.env.example`）、目录结构概览
- [x] 1.2 新增 `.editorconfig`：UTF-8、Java/XML/YAML 用 4 空格、前端用 2 空格、统一行尾与文件末尾换行
- [x] 1.3 在 `pom.xml` 引入 `spotless-maven-plugin`，配置 Java 风格（palantirJavaFormat，4 空格）、import 顺序、去除无用 import，并将 `spotless:check` 绑定到 `verify` 阶段
- [ ] 1.4 运行 `mvn spotless:apply` 统一现有代码格式（修正如 `MyLoggerAdvisor` 的 Tab 缩进），确认编译通过 —— **待本地执行**（当前环境无 JDK/Maven）；`MyLoggerAdvisor` Tab 缩进已手动修正
- [ ] 1.5 （可选）引入 checkstyle —— 按 design 决策**暂不引入**，仅 Spotless 起步

## 2. 测试基线

- [x] 2.1 创建 `src/test/java/com/lin/aiagent` 目录结构
- [x] 2.2 新增最小基线测试 `ApiResponseTest`（纯单元、不依赖外网 LLM，`mvn test` 默认执行）
- [x] 2.3 新增 `LinAiAgentApplicationIT`（`@SpringBootTest` 上下文加载），打 `@Tag("integration")`，默认被 Surefire 排除，仅 `mvn test -Pintegration` 运行

## 3. 统一 API 返回封装

- [x] 3.1 在 `support/web/` 新增 `ApiResponse<T>`（record，含 `code`/`message`/`data` 及 `ok(...)`/`fail(...)`/`badRequest(...)` 静态工厂）
- [x] 3.2 定义业务错误码约定 `ApiCode`（成功 0、客户端 400xx、服务端 500xx）
- [x] 3.3 将非流式接口改造为返回 `ApiResponse<T>`：HealthController、OssController、PersonaController、ChatHistoryController；FileController（二进制下载）改为以异常交全局处理器
- [x] 3.4 流式接口统一错误事件：AiController 各 SSE 端点 `onErrorResume` 发送 `event: error`，前端 `api/sse.js` 监听并解析

## 4. 全局异常处理

- [x] 4.1 实现 `GlobalExceptionHandler`（`@RestControllerAdvice`），统一转换为 `ApiResponse` 错误体并 `log.error` 记录堆栈
- [x] 4.2 移除散落在 Controller 的重复 try-catch 错误拼装（OssController、PersonaController、FileController），改为抛出/交由全局处理
- [x] 4.3 消除项目中所有 `printStackTrace()`（`FileBasedChatMemory` ×2、`ReActAgent` ×1），改用 SLF4J

## 5. 代码约定落地

- [~] 5.1 统一依赖注入：AiController（`@Resource`→构造器）、AmapPlacesSearchTool（`@Autowired`→构造器）已完成；**MoodSupportApp 暂缓**——其 `ToolCallback[] allTools` 命名数组 Bean 与多个同类型 `VectorStore` 的构造器解析语义需本地构建验证，留待后续 change
- [x] 5.2 统一日志：将 `MyLoggerAdvisor` 完整 Prompt/回复降为 DEBUG（并修正 Tab 缩进）；MoodSupportApp 完整回复 `log.info`→`log.debug`
- [x] 5.3 统一 HTTP 客户端选型约定（WebFlux 优先 `WebClient`），已在 README「开发规范」记录

## 6. 校验与归档

- [ ] 6.1 运行 `mvn spotless:check && mvn test` 全部通过 —— **待本地执行**（当前环境无 JDK/Maven）
- [x] 6.2 运行 `openspec validate establish-dev-standards --strict` 通过
- [x] 6.3 自检各 spec 场景：ApiResponse/错误码/全局异常/printStackTrace/SSE 错误事件/注入与日志均已落地或留有明确说明
