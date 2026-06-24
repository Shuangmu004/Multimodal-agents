# Lin AI Agent (Multimodal-agents)

基于 **Spring Boot 3.4.4 / WebFlux / Java 21 / Spring AI** 的多智能体后端，配合独立的 **Vue 3 + Vite** 前端（`web/`）。提供「心晴」情绪支持对话、Manus 超级智能体（多模态、工具调用、任务编排）、RAG 知识库、长期记忆等能力。

## 技术栈

| 层 | 技术 |
|----|------|
| 运行时 | Java 21、Spring Boot 3.4.4、Spring WebFlux（响应式） |
| AI | Spring AI 1.0.0、Spring AI Alibaba 1.0.0.2（DashScope / 通义千问） |
| 数据 | PostgreSQL + pgvector（向量存储）、Spring JDBC |
| 工具/集成 | Spring AI MCP Client、阿里云 OSS、高德地图、Hutool、Jsoup |
| 文档 | springdoc-openapi（Swagger UI） |
| 前端 | Vue 3、Vite、vue-router、axios |

## 目录结构

```
Multimodal-agents/
├── pom.xml                     # Maven 后端
├── README.md
├── .editorconfig               # 统一编辑器风格
├── .env.example                # 环境变量模板
├── src/main/java/com/lin/aiagent/
│   ├── api/http/               # REST 控制器
│   ├── agent/                  # Agent 基类与实现（ReAct / ToolCall / LinManus）
│   ├── app/                    # 应用入口（心晴）
│   ├── config/                 # Spring 配置
│   ├── infrastructure/         # 记忆、RAG、向量库
│   ├── integration/tools/      # Spring AI Tool 工具集
│   ├── orchestration/          # 任务编排
│   ├── prompt/                 # Prompt（集中管理，演进中）
│   ├── service/                # 业务服务
│   └── support/                # Advisor、统一返回、SSE、常量
├── src/main/resources/         # application*.yml、schema.sql、mcp-servers.json、RAG 文档
├── src/test/java/              # 测试
└── web/                        # Vue 3 前端
```

## 本地启动

### 前置条件

- JDK 21、Maven 3.9+
- PostgreSQL（建库 `lin_ai_agent`，并安装 `pgvector` 扩展；表结构见 `src/main/resources/schema.sql`，应用启动会自动执行）
- Node 18+（运行前端）
- DashScope（通义千问）API Key

### 1. 配置环境变量

后端读取环境变量占位符。本地 IDE 运行推荐使用 `src/main/resources/application-local.yml`（参考同目录 `application-local.yml.example`）；脚本/容器运行可复制 `.env.example` 为 `.env` 并填写：

```bash
cp .env.example .env
# 编辑 .env，至少填写 DASHSCOPE_API_KEY 与数据库连接
```

必需 / 常用环境变量（详见 `.env.example`）：

| 变量 | 说明 |
|------|------|
| `SERVER_PORT` | 后端端口（默认 `8124`） |
| `SPRING_PROFILES_ACTIVE` | 激活的 profile（默认 `local`，生产用 `prod`） |
| `SPRING_DATASOURCE_URL` / `_USERNAME` / `_PASSWORD` | PostgreSQL 连接 |
| `DASHSCOPE_API_KEY` | 通义千问 API Key（**必填**） |
| `DASHSCOPE_CHAT_MODEL` / `DASHSCOPE_VISION_MODEL` | 对话 / 视觉模型名 |
| `TAVILY_API_KEY` | Tavily 联网搜索（可选） |
| `AMAP_API_KEY` / `AMAP_MAPS_API_KEY` | 高德地图（Java 工具与 MCP 子进程共用，设相同值） |
| `ALIYUN_OSS_*` | 阿里云 OSS（图片上传预签名） |
| `LIN_AGENT_TERMINAL_ENABLED` | 是否启用终端工具（生产建议关闭） |

> 说明：后端 base-path 为 `/api`，默认端口 `8124`，即接口前缀形如 `http://localhost:8124/api/...`。

### 2. 启动后端

```bash
mvn spring-boot:run
# 或
mvn clean package && java -jar target/lin-ai-agent-0.0.1-SNAPSHOT.jar
```

启动后：
- API 文档：`http://localhost:8124/api/swagger-ui.html`
- 健康检查：`http://localhost:8124/api/health`

### 3. 启动前端

```bash
cd web
npm install
npm run dev
```

前端开发服务器默认代理 `/api` 到 `http://localhost:8124`（见 `web/vite.config.js`）。

## 开发规范

提交前请确保通过格式化与测试：

```bash
mvn spotless:apply   # 一键格式化（统一缩进、import）
mvn spotless:check   # 校验格式（CI / verify 阶段执行）
mvn test             # 运行单元测试（默认排除 integration 组）
mvn test -Pintegration   # 运行依赖外部服务的集成测试
```

主要约定（详见 `openspec/`）：

- **依赖注入**：统一构造器注入（`@RequiredArgsConstructor`），不使用 `@Autowired` / `@Resource` 字段注入。
- **API 返回**：非流式接口统一返回 `ApiResponse<T>`（`code` / `message` / `data`）；流式（SSE）接口在出错时发送统一的 `error` 事件。
- **异常处理**：交由全局异常处理器统一封装，禁止 `printStackTrace()`，一律用 SLF4J 记录。
- **日志**：使用 `@Slf4j` 并带 `[模块名]` 前缀；完整 Prompt / 模型回复仅在 DEBUG 级别输出。
- **HTTP 客户端**：出站调用优先 `WebClient`。

## 许可证

内部项目，暂未声明开源许可证。
