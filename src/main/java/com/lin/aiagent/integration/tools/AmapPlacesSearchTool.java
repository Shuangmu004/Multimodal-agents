package com.lin.aiagent.integration.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * 高德地图地点搜索工具
 * 使用高德 Web 服务 API（国内直连，不走代理）
 */
@Slf4j
@Component
public class AmapPlacesSearchTool {

    private static final Pattern CHAIN_POI = Pattern.compile(
            "(麦当劳|肯德基|星巴克|必胜客|汉堡王|海底捞|瑞幸|喜茶|奈雪|蜜雪冰城|塔斯汀|沙县小吃|兰州拉面)");

    private final String apiKey;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate = new RestTemplate();

    public AmapPlacesSearchTool(@Value("${amap.key}") String apiKey, ObjectMapper objectMapper) {
        this.apiKey = apiKey;
        this.objectMapper = objectMapper;
    }

    /**
     * 编排层「地图问答」专用：先锚定地标（如某校区）再周边搜 POI，并带城市限定，避免同名店跨城串结果。
     */
    public String searchMapAnswer(String userQuery) {
        if (userQuery == null || userQuery.isBlank()) {
            return "未提供地点问题，无法检索。";
        }
        try {
            String city = inferCityFromNaturalQuery(userQuery);
            String chain = extractChainRestaurantKeyword(userQuery);
            String landmark = extractLandmarkBeforeNear(userQuery);

            if (landmark != null && city != null && chain != null) {
                String loc = fetchFirstPoiLocation(landmark, city);
                if (loc != null) {
                    String around = placeAroundSearch(loc, chain, 8000, 8);
                    if (around != null && !around.isBlank() && !around.startsWith("未找到")) {
                        return "（已以「" + landmark + "」为中心，在「" + city + "」市内检索附近「" + chain + "」）\n\n" + around;
                    }
                    log.info("[AmapPlacesSearchTool] around empty, fallback text. landmark={} chain={}", landmark, chain);
                }
            }
            if (city != null && chain != null) {
                String text = placeTextSearch(chain, city, true, 8);
                if (text != null && !text.startsWith("高德地图检索失败") && !text.startsWith("未找到")) {
                    return "（城市限定：" + city + "，关键词：" + chain + "）\n\n" + text;
                }
            }
            if (city != null) {
                String text = placeTextSearch(userQuery, city, true, 8);
                if (text != null) {
                    return "（城市限定：" + city + "）\n\n" + text;
                }
            }
        } catch (Exception e) {
            log.warn("[AmapPlacesSearchTool] searchMapAnswer failed, legacy search: {}", e.getMessage());
        }
        return searchPlaces(userQuery);
    }

    @Tool(name = "searchPlaces",
          description = "当用户需要查找中国国内的地点、餐厅、景点、商铺的详细位置、地址和经纬度时，调用此工具。传入参数 query 为搜索关键词。")
    public String searchPlaces(
            @ToolParam(description = "搜索关键词，例如：北京烤鸭餐厅、上海迪士尼乐园、深圳腾讯大厦") String query) {
        try {
            String city = inferCityFromNaturalQuery(query);
            if (city != null) {
                return placeTextSearch(query, city, true, 5);
            }
            return placeTextSearch(query, null, false, 5);
        } catch (Exception e) {
            log.error("[AmapPlacesSearchTool] 搜索异常, query={}", query, e);
            return "高德地图检索失败，请稍后再试或检查关键词。错误：" + e.getMessage();
        }
    }

    private String placeTextSearch(String keywords, String city, boolean cityLimit, int count) throws Exception {
        UriComponentsBuilder b = UriComponentsBuilder.fromUriString("https://restapi.amap.com/v3/place/text")
                .queryParam("keywords", keywords)
                .queryParam("key", apiKey)
                .queryParam("count", count)
                .queryParam("output", "JSON");
        if (city != null && !city.isBlank()) {
            b.queryParam("city", city);
            if (cityLimit) {
                b.queryParam("citylimit", "true");
            }
        }
        URI uri = b.encode(StandardCharsets.UTF_8).build().toUri();
        String rawResponse = restTemplate.getForObject(uri, String.class);
        log.info("[AmapPlacesSearchTool] text search keywords={} city={} citylimit={}", keywords, city, cityLimit);
        return parsePoiResponse(rawResponse, keywords);
    }

    private String placeAroundSearch(String locationLngLat, String keywords, int radiusMeters, int count) throws Exception {
        URI uri = UriComponentsBuilder.fromUriString("https://restapi.amap.com/v3/place/around")
                .queryParam("key", apiKey)
                .queryParam("location", locationLngLat)
                .queryParam("keywords", keywords)
                .queryParam("radius", radiusMeters)
                .queryParam("count", count)
                .queryParam("output", "JSON")
                .encode(StandardCharsets.UTF_8)
                .build()
                .toUri();
        String rawResponse = restTemplate.getForObject(uri, String.class);
        log.info("[AmapPlacesSearchTool] around search loc={} keywords={} r={}", locationLngLat, keywords, radiusMeters);
        return parsePoiResponse(rawResponse, keywords);
    }

    private String fetchFirstPoiLocation(String landmarkKeywords, String city) {
        try {
            String raw = null;
            URI uri = UriComponentsBuilder.fromUriString("https://restapi.amap.com/v3/place/text")
                    .queryParam("keywords", landmarkKeywords)
                    .queryParam("city", city)
                    .queryParam("citylimit", "true")
                    .queryParam("key", apiKey)
                    .queryParam("count", 3)
                    .queryParam("output", "JSON")
                    .encode(StandardCharsets.UTF_8)
                    .build()
                    .toUri();
            raw = restTemplate.getForObject(uri, String.class);
            JsonNode root = objectMapper.readTree(raw);
            if (!"1".equals(root.path("status").asText(""))) {
                return null;
            }
            JsonNode pois = root.path("pois");
            if (!pois.isArray() || pois.isEmpty()) {
                return null;
            }
            String loc = pois.get(0).path("location").asText("").trim();
            return loc.isEmpty() ? null : loc;
        } catch (Exception e) {
            log.warn("[AmapPlacesSearchTool] landmark geocode failed: {}", e.getMessage());
            return null;
        }
    }

    private String parsePoiResponse(String rawResponse, String queryForMessage) throws Exception {
        if (rawResponse == null || rawResponse.isBlank()) {
            return "高德地图检索失败，API 返回为空，请稍后再试。";
        }
        JsonNode root = objectMapper.readTree(rawResponse);
        String status = root.path("status").asText("");
        if (!"1".equals(status)) {
            String info = root.path("info").asText("未知错误");
            log.warn("[AmapPlacesSearchTool] 高德 API 返回失败, status={}, info={}", status, info);
            return "高德地图检索失败：" + info + "，请检查关键词或稍后再试。";
        }
        JsonNode pois = root.path("pois");
        if (pois.isMissingNode() || !pois.isArray() || pois.isEmpty()) {
            return "未找到与\"" + queryForMessage + "\"相关的地点，请尝试更换关键词。";
        }
        StringBuilder sb = new StringBuilder("为您找到以下地点：\n");
        int count = 0;
        for (JsonNode poi : pois) {
            if (count >= 8) {
                break;
            }
            count++;
            String name = poi.path("name").asText("");
            String type = poi.path("type").asText("");
            String address = poi.path("address").asText("");
            String location = poi.path("location").asText("");
            String pname = poi.path("pname").asText("");
            String cityname = poi.path("cityname").asText("");
            String adname = poi.path("adname").asText("");

            if (address.equals("[]") || address.isBlank()) {
                address = "";
            }
            sb.append(count).append(". 名称：").append(name);
            if (!type.isBlank()) {
                sb.append("，类型：").append(type);
            }
            if (!address.isBlank()) {
                sb.append("，地址：").append(address);
            }
            if (!pname.isBlank() || !cityname.isBlank() || !adname.isBlank()) {
                sb.append("，行政区：").append(pname).append(cityname).append(adname);
            }
            if (!location.isBlank()) {
                sb.append("，坐标：").append(location);
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    static String inferCityFromNaturalQuery(String q) {
        if (q == null) {
            return null;
        }
        if (q.contains("深圳")) {
            return "深圳";
        }
        if (q.contains("广州")) {
            return "广州";
        }
        if (q.contains("上海")) {
            return "上海";
        }
        if (q.contains("北京")) {
            return "北京";
        }
        if (q.contains("杭州")) {
            return "杭州";
        }
        if (q.contains("成都")) {
            return "成都";
        }
        if (q.contains("武汉")) {
            return "武汉";
        }
        if (q.contains("西安")) {
            return "西安";
        }
        if (q.contains("南京")) {
            return "南京";
        }
        if (q.contains("重庆")) {
            return "重庆";
        }
        return null;
    }

    static String extractChainRestaurantKeyword(String q) {
        if (q == null) {
            return null;
        }
        var m = CHAIN_POI.matcher(q);
        if (m.find()) {
            return m.group(1);
        }
        if (q.contains("餐厅") || q.contains("饭馆") || q.contains("吃饭")) {
            return "餐厅";
        }
        return null;
    }

    static String extractLandmarkBeforeNear(String q) {
        if (q == null || q.isBlank()) {
            return null;
        }
        String[] splitters = {"最近的", "最近", "附近", "周边", "在哪儿", "在哪", "哪里", "哪"};
        int cut = q.length();
        for (String s : splitters) {
            int i = q.indexOf(s);
            if (i > 0 && i < cut) {
                cut = i;
            }
        }
        if (cut >= q.length() || cut < 3) {
            return null;
        }
        String head = q.substring(0, cut).trim().replaceAll("的\\s*$", "");
        if (head.length() < 4) {
            return null;
        }
        if (head.matches(".*(校区|大学|学院|商场|广场|公园|高铁站|火车站|机场|医院|小区|大厦|中心|地铁站).*")) {
            return head;
        }
        return null;
    }
}
