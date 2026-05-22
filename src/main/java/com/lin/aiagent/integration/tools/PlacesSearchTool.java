package com.lin.aiagent.integration.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.ArrayList;
import java.util.List;

/**
 * Brave Places 搜索工具：搜索本地地点、商家、餐厅等
 */
@Slf4j
public class PlacesSearchTool {

    private static final int TIMEOUT_MS = 15000;
    private final RestClient restClient;
    private final String apiKey;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public PlacesSearchTool(String apiKey) {
        this.apiKey = apiKey;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setProxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", 7890)));
        factory.setConnectTimeout(TIMEOUT_MS);
        factory.setReadTimeout(TIMEOUT_MS);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    @Tool(description = "Search for local places, businesses, restaurants, hotels, shops etc. using Brave Places Search. " +
            "Returns name, address, rating, phone, opening hours and other details. " +
            "Use this when the user asks about nearby places, local businesses, restaurants, or any location-based query.")
    public String searchPlaces(
            @ToolParam(description = "Place search query, e.g. 'pizza restaurants in Beijing' or 'hotels near Tiananmen'") String query) {
        try {
            // Step 1: 获取地点 ID 列表，降级为 String 接收防止 UnknownContentTypeException
            String rawSearchResponse = restClient.get()
                    .uri("https://api.search.brave.com/res/v1/local/search?q={q}&count=5", query)
                    .header("Accept", "application/json")
                    .header("X-Subscription-Token", apiKey)
                    .retrieve()
                    .body(String.class);

            log.info("[PlacesSearchTool] searchPlaces API 原始返回: {}", rawSearchResponse);

            if (rawSearchResponse == null || rawSearchResponse.isBlank()) {
                return "No places found for: " + query;
            }

            JsonNode searchResponse;
            try {
                searchResponse = objectMapper.readTree(rawSearchResponse);
            } catch (Exception parseEx) {
                log.error("[PlacesSearchTool] Step1 JSON 解析失败，原始内容已打印，query={}", query, parseEx);
                return "工具调用失败，外部 API 返回了非预期的格式，请检查参数或网络。原始响应片段: "
                        + rawSearchResponse.substring(0, Math.min(200, rawSearchResponse.length()));
            }

            JsonNode results = searchResponse.path("results");
            if (results.isMissingNode() || !results.isArray() || results.isEmpty()) {
                return "No places found for: " + query;
            }

            // 收集 place IDs
            List<String> ids = new ArrayList<>();
            for (JsonNode item : results) {
                String id = item.path("id").asText("");
                if (!id.isBlank()) ids.add(id);
                if (ids.size() >= 5) break;
            }

            if (ids.isEmpty()) {
                return formatBasicResults(results);
            }

            // Step 2: 获取详细 POI 信息，同样降级为 String
            String idsParam = String.join(",", ids);
            try {
                String rawPoisResponse = restClient.get()
                        .uri("https://api.search.brave.com/res/v1/local/pois?ids={ids}", idsParam)
                        .header("Accept", "application/json")
                        .header("X-Subscription-Token", apiKey)
                        .retrieve()
                        .body(String.class);

                log.info("[PlacesSearchTool] POIs API 原始返回: {}", rawPoisResponse);

                if (rawPoisResponse != null && !rawPoisResponse.isBlank()) {
                    try {
                        JsonNode poisResponse = objectMapper.readTree(rawPoisResponse);
                        if (poisResponse.has("results")) {
                            return formatPoiResults(poisResponse.path("results"));
                        }
                    } catch (Exception parseEx) {
                        log.error("[PlacesSearchTool] Step2 JSON 解析失败", parseEx);
                    }
                }
            } catch (Exception e) {
                log.warn("[PlacesSearchTool] POI 详情获取失败，降级到基础结果", e);
            }

            // POI 详情获取失败，回落到基础结果
            return formatBasicResults(results);

        } catch (Exception e) {
            log.error("[PlacesSearchTool] searchPlaces 整体异常, query={}", query, e);
            return "工具调用失败，外部 API 返回了非预期的格式，请检查参数或网络。错误: "
                    + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private String formatBasicResults(JsonNode results) {
        List<String> items = new ArrayList<>();
        for (JsonNode item : results) {
            StringBuilder sb = new StringBuilder();
            sb.append("📍 ").append(item.path("name").asText(""));
            String addr = item.path("address").path("streetAddress").asText("");
            if (!addr.isBlank()) sb.append("\n地址: ").append(addr);
            String rating = item.path("rating").path("ratingValue").asText("");
            if (!rating.isBlank()) sb.append("\n评分: ").append(rating);
            items.add(sb.toString());
        }
        return items.isEmpty() ? "No places found" : String.join("\n\n", items);
    }

    private String formatPoiResults(JsonNode results) {
        List<String> items = new ArrayList<>();
        for (JsonNode item : results) {
            StringBuilder sb = new StringBuilder();
            sb.append("📍 ").append(item.path("name").asText(""));
            JsonNode addr = item.path("address");
            if (!addr.isMissingNode()) {
                String street = addr.path("streetAddress").asText("");
                String city = addr.path("addressLocality").asText("");
                if (!street.isBlank()) sb.append("\n地址: ").append(street);
                if (!city.isBlank()) sb.append(", ").append(city);
            }
            String phone = item.path("phone").asText("");
            if (!phone.isBlank()) sb.append("\n电话: ").append(phone);
            JsonNode rating = item.path("rating");
            if (!rating.isMissingNode()) {
                String rv = rating.path("ratingValue").asText("");
                String rc = rating.path("ratingCount").asText("");
                if (!rv.isBlank()) sb.append("\n评分: ").append(rv);
                if (!rc.isBlank()) sb.append(" (").append(rc).append("人评价)");
            }
            String hours = item.path("openingHours").asText("");
            if (!hours.isBlank()) sb.append("\n营业时间: ").append(hours);
            String website = item.path("url").asText("");
            if (!website.isBlank()) sb.append("\n官网: ").append(website);
            items.add(sb.toString());
        }
        return items.isEmpty() ? "No POI details found" : String.join("\n\n", items);
    }
}

