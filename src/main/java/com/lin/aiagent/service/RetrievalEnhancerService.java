package com.lin.aiagent.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 独立检索增强层：Query 改写 / HyDE / 多查询聚合。
 */
@Service
@Slf4j
public class RetrievalEnhancerService {

    private static final Pattern PREFIX_PATTERN = Pattern.compile("^(?:\\d+[\\.)、:：-]\\s*|[-•*]\\s*|改写\\d*[：:]\\s*)");

    private static final String REWRITE_SYSTEM_PROMPT = "你是检索增强助手。请把用户查询改写为更适合检索的中文短句。" +
            "要求：\\n" +
            "1) 仅输出 2 行，每行 1 条改写；\\n" +
            "2) 不要输出解释、序号、引号、Markdown；\\n" +
            "3) 保持中文输出，语义与原问题一致但表达更具体。";

    private static final String HYDE_SYSTEM_PROMPT = "你是检索增强助手。请基于用户查询，生成一段用于向量检索的“假设性答案摘要”。" +
            "要求：\\n" +
            "1) 必须是中文；\\n" +
            "2) 长度 80~160 字；\\n" +
            "3) 只输出摘要正文，不要标题、不要解释、不要 Markdown。";

    private final ChatClient chatClient;

    public RetrievalEnhancerService(ChatClient.Builder chatClientBuilder) {
        this.chatClient = chatClientBuilder.build();
    }

    /**
     * 原始 query + 2 条改写（去重、去空、最多 3 条）。
     */
    public List<String> buildQueryVariants(String query) {
        String original = safeTrim(query);
        if (!StringUtils.hasText(original)) {
            return List.of();
        }

        LinkedHashSet<String> variants = new LinkedHashSet<>();
        variants.add(original);

        try {
            String content = chatClient.prompt()
                    .system(REWRITE_SYSTEM_PROMPT)
                    .user("原始查询：" + original)
                    .call()
                    .content();

            if (StringUtils.hasText(content)) {
                List<String> rewrites = content.lines()
                        .map(this::normalizeLine)
                        .filter(StringUtils::hasText)
                        .filter(v -> !v.equalsIgnoreCase(original))
                        .distinct()
                        .limit(2)
                        .collect(Collectors.toList());
                variants.addAll(rewrites);
            }
        } catch (Exception e) {
            log.warn("[RetrievalEnhancer] buildQueryVariants failed, query={}: {}", original, e.getMessage());
        }

        List<String> result = variants.stream()
                .filter(StringUtils::hasText)
                .limit(3)
                .collect(Collectors.toList());
        List<String> finalResult = result.isEmpty() ? List.of(original) : result;
        int rewriteCount = Math.max(finalResult.size() - 1, 0);
        log.info("[RetrievalEnhancer] query='{}', rewrites={}, hydeSuccess={}", original, rewriteCount, false);
        return finalResult;
    }

    /**
     * 生成 80~160 字的 HyDE 假设性答案摘要；失败返回空字符串。
     */
    public String buildHydeQuery(String query) {
        String original = safeTrim(query);
        if (!StringUtils.hasText(original)) {
            return "";
        }

        try {
            String content = chatClient.prompt()
                    .system(HYDE_SYSTEM_PROMPT)
                    .user("用户查询：" + original)
                    .call()
                    .content();

            String hyde = normalizeLine(content);
            boolean hydeSuccess = StringUtils.hasText(hyde) && hyde.length() >= 80;
            if (!hydeSuccess) {
                log.info("[RetrievalEnhancer] query='{}', rewrites={}, hydeSuccess={}", original, 0, false);
                return "";
            }
            if (hyde.length() > 160) {
                hyde = hyde.substring(0, 160);
            }
            log.info("[RetrievalEnhancer] query='{}', rewrites={}, hydeSuccess={}", original, 0, true);
            return hyde;
        } catch (Exception e) {
            log.warn("[RetrievalEnhancer] buildHydeQuery failed, query={}: {}", original, e.getMessage());
            return "";
        }
    }

    /**
     * variants + hyde（若不为空），统一去重。
     */
    public List<String> buildEnhancedQueries(String query) {
        String original = safeTrim(query);
        if (!StringUtils.hasText(original)) {
            return List.of();
        }

        try {
            List<String> variants = buildQueryVariants(original);
            String hyde = buildHydeQuery(original);

            LinkedHashSet<String> merged = new LinkedHashSet<>(variants);
            if (StringUtils.hasText(hyde)) {
                merged.add(hyde);
            }
            if (merged.isEmpty()) {
                merged.add(original);
            }

            int rewriteCount = Math.max(variants.size() - 1, 0);
            log.info("[RetrievalEnhancer] query='{}', rewrites={}, hydeSuccess={}", original, rewriteCount, StringUtils.hasText(hyde));
            return List.copyOf(merged);
        } catch (Exception e) {
            log.warn("[RetrievalEnhancer] buildEnhancedQueries failed, query={}: {}", original, e.getMessage());
            return List.of(original);
        }
    }

    private String normalizeLine(String line) {
        if (!StringUtils.hasText(line)) {
            return "";
        }
        String cleaned = line.trim();
        cleaned = cleaned.replace("`", "").replace("\"", "");
        cleaned = PREFIX_PATTERN.matcher(cleaned).replaceFirst("").trim();
        return cleaned;
    }

    private String safeTrim(String value) {
        return value == null ? "" : value.trim();
    }
}
