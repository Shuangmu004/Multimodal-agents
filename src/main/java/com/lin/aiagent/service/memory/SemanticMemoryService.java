package com.lin.aiagent.service.memory;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.lin.aiagent.service.RetrievalEnhancerService;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * 语义级长期记忆服务（LTM）- 右脑
 * 负责：自动提炼事实 / 语义召回 / 前端可见的记忆管理（增删查）。
 */
@Service
@Slf4j
public class SemanticMemoryService {

    /**
     * 结构化记忆提取结果 DTO
     */
    public record MemoryExtractionResult(
            @JsonPropertyDescription("提取到的有价值的长期语义记忆列表。如果没有提取到任何有价值的信息，必须返回空数组 []，严禁返回 null 或包含空字符串的数组。")
            List<String> memories
    ) {}

    private static final String MEMORY_EXTRACTOR_SYSTEM_PROMPT =
            "你是一个专业的用户画像和记忆提取器。请阅读用户输入，提取出关于用户的长期事实（如职业、偏好、习惯、忌口、地点等）。\n" +
            "【严格禁令】：\n" +
            "1. 绝不允许提取'你好'、'谢谢'、'帮我生成PDF'等无价值的操作类对话。\n" +
            "2. 绝不允许在数组中放入空字符串 \"\" 或 markdown 符号 \"**\"。\n" +
            "3. 如果本次对话没有任何有价值的新记忆，必须返回空的 JSON 数组 []。\n" +
            "4. 每条记忆必须是完整的中文描述，如'用户饮食忌口：不吃香菜'。\n\n" +
            "{format}";

    private final VectorStore ltmVectorStore;
    private final ChatClient memoryExtractorClient;
    private final RetrievalEnhancerService retrievalEnhancerService;

    /**
     * true：召回前用 LLM 做查询改写 + HyDE，检索更准但每轮多 1～2 次模型调用，首字明显变慢。
     * false：仅用当前用户句做向量检索，延迟低。
     */
    @Value("${ai.memory.recall-enhanced-queries:false}")
    private boolean recallEnhancedQueries;

    public SemanticMemoryService(
            @Qualifier("ltmVectorStore") VectorStore ltmVectorStore,
            ChatClient.Builder chatClientBuilder,
            RetrievalEnhancerService retrievalEnhancerService) {
        this.ltmVectorStore = ltmVectorStore;
        this.memoryExtractorClient = chatClientBuilder.build();
        this.retrievalEnhancerService = retrievalEnhancerService;
    }

    // ----------------------------------------------------------------
    // 自动提炼（对话后台暗线）
    // ----------------------------------------------------------------

    /**
     * 异步提炼并保存记忆。由 BaseAgent 在每轮对话结束后自动调用。
     */
    @Async
    public void extractAndSaveMemory(String userId, String userMessage) {
        if (userId == null || userId.isBlank() || userMessage == null || userMessage.isBlank()) return;
        try {
            BeanOutputConverter<MemoryExtractionResult> converter =
                    new BeanOutputConverter<>(MemoryExtractionResult.class);

            PromptTemplate promptTemplate = new PromptTemplate(MEMORY_EXTRACTOR_SYSTEM_PROMPT);
            promptTemplate.add("format", converter.getFormat());
            String systemPrompt = promptTemplate.render();

            String responseText = memoryExtractorClient.prompt()
                    .system(systemPrompt)
                    .user(userMessage)
                    .call()
                    .content();

            if (responseText == null || responseText.isBlank()) {
                log.debug("[LTM] Empty response from extractor for userId={}", userId);
                return;
            }

            MemoryExtractionResult result = converter.convert(responseText);
            if (result == null || result.memories() == null || result.memories().isEmpty()) {
                log.debug("[LTM] No memories extracted for userId={}", userId);
                return;
            }

            List<String> validMemories = result.memories().stream()
                    .filter(StringUtils::hasText)
                    .map(String::trim)
                    .filter(m -> !m.equals("**") && !m.equals("*") && m.length() > 3)
                    .filter(m -> !m.contains("帮我") && !m.contains("生成") && !m.contains("PDF"))
                    .collect(Collectors.toList());

            if (validMemories.isEmpty()) {
                log.debug("[LTM] All extracted memories filtered out for userId={}", userId);
                return;
            }

            for (String memory : validMemories) {
                addMemory(userId, memory);
            }
            log.info("[LTM] Saved {} memories for userId={}: {}", validMemories.size(), userId, validMemories);

        } catch (Exception e) {
            log.warn("[LTM] extractAndSaveMemory failed for userId={}: {}", userId, e.getMessage());
        }
    }

    /**
     * 语义召回：增强查询并行检索，过滤该用户后聚合去重，返回 top-6 记忆文本。
     */
    public String recallMemories(String userId, String currentQuery) {
        if (userId == null || userId.isBlank() || currentQuery == null || currentQuery.isBlank()) return "";
        try {
            List<String> enhancedQueries = recallEnhancedQueries
                    ? retrievalEnhancerService.buildEnhancedQueries(currentQuery)
                    : List.of(currentQuery);
            if (enhancedQueries.isEmpty()) {
                enhancedQueries = List.of(currentQuery);
            }

            List<CompletableFuture<List<Document>>> futures = enhancedQueries.stream()
                    .map(query -> CompletableFuture.supplyAsync(() -> doSimilaritySearch(userId, query)))
                    .toList();

            LinkedHashSet<String> merged = new LinkedHashSet<>();
            for (CompletableFuture<List<Document>> future : futures) {
                List<Document> docs = future.exceptionally(ex -> {
                    log.warn("[LTM] parallel recall failed for userId={}: {}", userId, ex.getMessage());
                    return List.of();
                }).join();

                docs.stream()
                        .map(Document::getText)
                        .filter(StringUtils::hasText)
                        .map(String::trim)
                        .forEach(merged::add);
            }

            String recalled = merged.stream()
                    .limit(6)
                    .collect(Collectors.joining("\n"));

            if (recalled.isBlank()) return "";
            log.info("[LTM] Recalled {} memories for userId={}, enhancedQueries={}", Math.min(merged.size(), 6), userId, enhancedQueries.size());
            return recalled;
        } catch (Exception e) {
            log.warn("[LTM] recallMemories failed for userId={}: {}", userId, e.getMessage());
            return "";
        }
    }

    private List<Document> doSimilaritySearch(String userId, String query) {
        if (!StringUtils.hasText(query)) {
            return List.of();
        }
        FilterExpressionBuilder fb = new FilterExpressionBuilder();
        SearchRequest request = SearchRequest.builder()
                .query(query)
                .topK(3)
                .filterExpression(fb.eq("userId", userId).build())
                .build();
        List<Document> results = ltmVectorStore.similaritySearch(request);
        return results == null ? List.of() : results;
    }

    // ----------------------------------------------------------------
    // 前端可见的记忆管理 API（明线操作）
    // ----------------------------------------------------------------

    /**
     * 添加一条自然语言记忆（前端纠正 / 手动补充时调用）。
     */
    public void addMemory(String userId, String content) {
        if (userId == null || userId.isBlank() || content == null || content.isBlank()) return;
        try {
            Document doc = new Document(
                    content,
                    Map.of("userId", userId, "timestamp", System.currentTimeMillis())
            );
            ltmVectorStore.add(List.of(doc));
            log.info("[LTM] Memory added for userId={}: {}", userId, content);
        } catch (Exception e) {
            log.warn("[LTM] addMemory failed for userId={}: {}", userId, e.getMessage());
        }
    }

    /**
     * 获取用户最近的记忆列表（前端查看用）。
     * 直接按 metadata 过滤查询，避免相似度查询漏掉刚写入的短文本记忆。
     */
    public List<MemoryItem> getRecentMemories(String userId, int limit) {
        if (userId == null || userId.isBlank()) return List.of();
        try {
            FilterExpressionBuilder fb = new FilterExpressionBuilder();
            SearchRequest request = SearchRequest.builder()
                    .query("记忆")
                    .topK(Math.max(limit * 5, 20))
                    .similarityThreshold(0.0)
                    .filterExpression(fb.eq("userId", userId).build())
                    .build();
            List<Document> docs = ltmVectorStore.similaritySearch(request);
            if (docs == null) return List.of();
            return docs.stream()
                    .filter(doc -> doc.getText() != null && !doc.getText().isBlank())
                    .map(doc -> {
                        MemoryItem item = new MemoryItem();
                        item.setId(doc.getId());
                        item.setContent(doc.getText());
                        Object ts = doc.getMetadata() != null ? doc.getMetadata().get("timestamp") : null;
                        item.setTimestamp(ts != null ? Long.parseLong(ts.toString()) : 0L);
                        return item;
                    })
                    .sorted(Comparator.comparingLong(MemoryItem::getTimestamp).reversed())
                    .limit(Math.max(1, limit))
                    .collect(Collectors.toList());
        } catch (Exception e) {
            log.warn("[LTM] getRecentMemories failed for userId={}: {}", userId, e.getMessage());
            return List.of();
        }
    }

    /**
     * 根据 Document ID 物理删除一条记忆（前端遗忘操作）。
     */
    public void deleteMemory(String memoryId) {
        if (memoryId == null || memoryId.isBlank()) return;
        try {
            ltmVectorStore.delete(List.of(memoryId));
            log.info("[LTM] Memory deleted, id={}", memoryId);
        } catch (Exception e) {
            log.warn("[LTM] deleteMemory failed for id={}: {}", memoryId, e.getMessage());
        }
    }

    // ----------------------------------------------------------------
    // 内部 DTO
    // ----------------------------------------------------------------

    @Data
    public static class MemoryItem {
        private String id;
        private String content;
        private long timestamp;
    }
}
