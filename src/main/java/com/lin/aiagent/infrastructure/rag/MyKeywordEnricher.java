package com.lin.aiagent.infrastructure.rag;

import jakarta.annotation.Resource;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.transformer.KeywordMetadataEnricher;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 基于 AI 的文档元信息增强器（为文档补充关键词元信息）
 */
@Component
public class MyKeywordEnricher {

    @Resource
    private ChatModel dashscopeChatModel;

    public List<Document> enrichDocuments(List<Document> documents) {
        // 过滤空内容文档，防止发送无效请求
        List<Document> validDocs = documents.stream()
                .filter(doc -> doc.getText() != null && !doc.getText().isBlank())
                .toList();
        if (validDocs.isEmpty()) {
            return documents;
        }
        KeywordMetadataEnricher keywordMetadataEnricher = new KeywordMetadataEnricher(dashscopeChatModel, 5);
        return keywordMetadataEnricher.apply(validDocs);
    }
}

