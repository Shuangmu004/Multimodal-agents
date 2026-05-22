package com.lin.aiagent.infrastructure.memory;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.springframework.ai.vectorstore.pgvector.PgVectorStore.PgDistanceType.COSINE_DISTANCE;
import static org.springframework.ai.vectorstore.pgvector.PgVectorStore.PgIndexType.HNSW;

/**
 * LTM（长期记忆）专用 VectorStore 配置。
 * 使用独立的表 ltm_vector_store，与知识库的 vector_store 完全隔离。
 * @Primary 确保在存在多个 VectorStore Bean（含 Spring AI 自动配置的默认 Bean）时，
 * 此 Bean 作为默认注入目标，避免 NoUniqueBeanDefinitionException。
 */
@Configuration
public class LtmVectorStoreConfig {

    @Bean(name = "ltmVectorStore")
    @Primary
    public VectorStore ltmVectorStore(JdbcTemplate jdbcTemplate, EmbeddingModel dashscopeEmbeddingModel) {
        return PgVectorStore.builder(jdbcTemplate, dashscopeEmbeddingModel)
                .dimensions(1536)
                .distanceType(COSINE_DISTANCE)
                .indexType(HNSW)
                .initializeSchema(true)
                .schemaName("public")
                .vectorTableName("ltm_vector_store")
                .maxDocumentBatchSize(10000)
                .build();
    }
}

