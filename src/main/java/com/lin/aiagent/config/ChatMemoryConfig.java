package com.lin.aiagent.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;

/**
 * 数据库客户端配置
 * Kryo/PgKryoChatMemory 已废弃，改用双表明文持久化方案。
 */
@Configuration
public class ChatMemoryConfig {

    @Bean
    public JdbcClient jdbcClient(DataSource dataSource) {
        return JdbcClient.create(dataSource);
    }
}

