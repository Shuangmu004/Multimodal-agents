package com.lin.aiagent;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Spring 上下文加载测试。依赖数据库 / DashScope 等外部环境，归入 {@code integration} 分组，
 * 默认被 Surefire 排除；全量运行：{@code mvn test -Pintegration}。
 */
@Tag("integration")
@SpringBootTest
class LinAiAgentApplicationIT {

    @Test
    void contextLoads() {}
}
