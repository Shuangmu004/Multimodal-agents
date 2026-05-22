package com.lin.aiagent.infrastructure.rag;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * 心晴助手向量数据库配置（初始化基于内存的向量数据库 Bean）
 */
@Configuration
@Slf4j
public class MoodSupportVectorStoreConfig {

    @Resource
    private MoodSupportDocumentLoader moodSupportDocumentLoader;

    @Resource
    private MyTokenTextSplitter myTokenTextSplitter;

    @Resource
    private MyKeywordEnricher myKeywordEnricher;

    @Bean
    VectorStore moodSupportVectorStore(EmbeddingModel dashscopeEmbeddingModel) {
        SimpleVectorStore simpleVectorStore = SimpleVectorStore.builder(dashscopeEmbeddingModel).build();
        List<Document> documentList = moodSupportDocumentLoader.loadMarkdowns();
//        List<Document> splitDocuments = myTokenTextSplitter.splitCustomized(documentList);
        List<Document> enrichedDocuments;
        try {
            enrichedDocuments = myKeywordEnricher.enrichDocuments(documentList);
        } catch (Exception e) {
            log.warn(
                    "[MoodSupportVectorStoreConfig] keyword enrich failed (e.g. DashScope unreachable), using raw documents: {}",
                    e.getMessage());
            enrichedDocuments = documentList;
        }
        try {
            simpleVectorStore.add(enrichedDocuments);
        } catch (Exception e) {
            log.warn("[MoodSupportVectorStoreConfig] preload embeddings failed, skip preload this boot: {}", e.getMessage());
        }
        return simpleVectorStore;
    }
}
