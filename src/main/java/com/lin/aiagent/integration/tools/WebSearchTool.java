package com.lin.aiagent.integration.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.lin.aiagent.service.RetrievalEnhancerService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 网页搜索工具（基于 Tavily API）
 */
public class WebSearchTool {

    private static final int TIMEOUT_MS = 15000;

    private final RestClient restClient;
    private final String apiKey;
    private final RetrievalEnhancerService retrievalEnhancerService;

    public WebSearchTool(String apiKey, RetrievalEnhancerService retrievalEnhancerService) {
        this.apiKey = apiKey;
        this.retrievalEnhancerService = retrievalEnhancerService;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(TIMEOUT_MS);
        requestFactory.setReadTimeout(TIMEOUT_MS);
        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }

    @Tool(description = "Search the web for information using Tavily. " +
            "ONLY call this tool when the user asks for information beyond internal knowledge. " +
            "Prefer searchNews for time-sensitive current-events queries.")
    public String searchWeb(
            @ToolParam(description = "Search query keyword") String query) {
        String actualQuery = query;
        try {
            List<String> variants = retrievalEnhancerService.buildQueryVariants(query);
            String rewritten = variants.size() > 1 ? variants.get(1) : variants.isEmpty() ? "" : variants.get(0);
            if (StringUtils.hasText(rewritten)) {
                actualQuery = rewritten;
            }
        } catch (Exception ignored) {
            actualQuery = query;
        }

        try {
            String result = searchWebWithQuery(query, actualQuery);
            if (!result.startsWith("No web results found") || actualQuery.equals(query)) {
                return result;
            }
            return searchWebWithQuery(query, query);
        } catch (Exception e) {
            if (!actualQuery.equals(query)) {
                try {
                    return searchWebWithQuery(query, query);
                } catch (Exception ignored) {
                    // ignore fallback exception
                }
            }
            return "Error searching web: " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private String searchWebWithQuery(String originalQuery, String actualQuery) {
        JsonNode response = restClient.post()
                .uri("https://api.tavily.com/search")
                .header("Content-Type", "application/json")
                .body(Map.of(
                        "api_key", apiKey,
                        "query", actualQuery,
                        "search_depth", "advanced",
                        "topic", "general",
                        "max_results", 5,
                        "include_answer", true
                ))
                .retrieve()
                .body(JsonNode.class);

        if (response == null) {
            return "No web results found for: " + originalQuery;
        }

        StringBuilder sb = new StringBuilder();
        String answer = response.path("answer").asText("");
        if (!answer.isBlank()) {
            sb.append("快速答案: ").append(answer).append("\n\n");
        }

        JsonNode results = response.path("results");
        if (results.isArray() && !results.isEmpty()) {
            List<String> lines = new ArrayList<>();
            int count = 0;
            for (JsonNode item : results) {
                if (count++ >= 5) break;
                String title = item.path("title").asText("");
                String snippet = item.path("content").asText("");
                String link = item.path("url").asText("");
                lines.add("标题: " + title + "\n摘要: " + snippet + "\n来源链接: " + link);
            }
            sb.append(String.join("\n\n", lines));
        }

        String result = sb.toString().trim();
        return result.isBlank() ? "No web results found for: " + originalQuery : result;
    }
}
