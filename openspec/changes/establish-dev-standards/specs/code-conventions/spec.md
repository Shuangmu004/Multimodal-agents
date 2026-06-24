## ADDED Requirements

### Requirement: 统一依赖注入方式
Spring 组件 SHALL 统一使用构造器注入（推荐配合 Lombok `@RequiredArgsConstructor`），字段注入注解 `@Autowired` 与 `@Resource` SHALL NOT 用于新代码；存量代码在合规改造时一并替换为构造器注入。

#### Scenario: 新增组件使用构造器注入
- **WHEN** 新增一个 `@Service`/`@Component`/`@RestController` 并需要依赖其他 Bean
- **THEN** 该依赖 SHALL 通过构造器（或 `@RequiredArgsConstructor` 生成的构造器）注入，而非 `@Autowired`/`@Resource` 字段注入

### Requirement: 统一日志规范
组件 SHALL 使用 SLF4J（推荐 Lombok `@Slf4j`）记录日志，日志消息 SHALL 带有可识别的 `[模块名]` 前缀。包含用户输入、完整 Prompt 或模型完整回复等敏感/大体量内容 SHALL NOT 在 INFO 级别全量打印，此类内容仅可在 DEBUG 级别或经脱敏后输出。

#### Scenario: 模块化日志前缀
- **WHEN** 任一组件输出日志
- **THEN** 日志内容 SHALL 以 `[模块名]` 形式前缀标识来源（如 `[AiController]`）

#### Scenario: 敏感内容不在 INFO 全量打印
- **WHEN** 需要记录完整 Prompt 或模型完整回复
- **THEN** 该内容 SHALL 仅在 DEBUG 级别输出或经脱敏处理，INFO 级别 SHALL NOT 全量打印原文

### Requirement: 统一 HTTP 客户端选型
发起出站 HTTP 调用时 SHALL 优先使用统一的客户端选型（WebFlux 项目优先 `WebClient`），SHALL NOT 在新代码中混用 `RestTemplate`、`RestClient` 与第三方 HTTP 工具；如有特例需在代码注释中说明理由。

#### Scenario: 新增出站调用
- **WHEN** 新增一处对外部服务的 HTTP 调用
- **THEN** 该调用 SHALL 使用项目约定的统一 HTTP 客户端，而非临时引入其他客户端实现
