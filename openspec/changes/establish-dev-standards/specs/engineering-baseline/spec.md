## ADDED Requirements

### Requirement: 项目 README
项目根目录 SHALL 提供 `README.md`，至少包含：项目简介、技术栈、本地启动步骤、必需环境变量说明、目录/模块结构概览。

#### Scenario: 新成员按 README 启动项目
- **WHEN** 一名新成员克隆仓库并仅依据 `README.md` 操作
- **THEN** 其能够配置所需环境变量并在本地成功启动后端服务，无需口头补充说明

#### Scenario: README 覆盖环境变量
- **WHEN** 代码通过环境变量占位符读取配置（如 `DASHSCOPE_API_KEY`、`SPRING_DATASOURCE_URL`）
- **THEN** `README.md` 中 SHALL 列出该变量的用途与示例来源（指向 `.env.example`）

### Requirement: 统一代码格式化
构建 SHALL 集成 Spotless（`spotless-maven-plugin`），统一 Java 代码风格，包括缩进（空格）、import 顺序与去除无用 import；并提供 `mvn spotless:apply` 一键格式化与 `mvn spotless:check` 校验。

#### Scenario: 提交不合规格式的代码
- **WHEN** 开发者提交的 Java 文件不符合 Spotless 配置（如使用 Tab 缩进或乱序 import）
- **THEN** `mvn spotless:check` SHALL 失败并指出不合规文件

#### Scenario: 一键格式化
- **WHEN** 开发者运行 `mvn spotless:apply`
- **THEN** 所有 Java 源文件被自动格式化为统一风格且 `mvn spotless:check` 通过

### Requirement: 编辑器统一配置
项目根目录 SHALL 提供 `.editorconfig`，统一字符集（UTF-8）、缩进风格与大小、行尾与文件末尾换行，覆盖 Java、XML、YAML、前端等主要文件类型。

#### Scenario: 跨编辑器一致缩进
- **WHEN** 不同开发者使用支持 EditorConfig 的编辑器打开同一文件
- **THEN** 其缩进与字符集设置 SHALL 与 `.editorconfig` 声明一致

### Requirement: 测试目录与最小测试基线
项目 SHALL 建立 `src/test/java` 测试目录结构，并提供至少一个可运行的基线测试（如 Spring 上下文加载测试），使 `mvn test` 默认可执行且不依赖外网 LLM。

#### Scenario: 默认测试不依赖外网
- **WHEN** 在无外网 LLM 凭据的环境运行 `mvn test`
- **THEN** 默认测试集 SHALL 通过，依赖外部服务的用例归入 `integration` 分组并被默认排除
