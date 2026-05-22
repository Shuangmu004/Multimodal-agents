package com.lin.aiagent.integration.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.lin.aiagent.orchestration.executor.FigureProfileRules;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * LLM Context 搜索工具（基于 Tavily Search API，返回结构化摘要）
 */
public class LlmContextSearchTool {

    private static final int TIMEOUT_MS = 15000;
    /** 人物/专题 PDF：排除易出导航噪声与梗列表的低质域 */
    private static final List<String> PROFILE_PDF_EXCLUDE_DOMAINS = List.of(
            "danmuxiu.cn", "douyin.com", "tiktok.com", "tieba.baidu.com",
            "wiki.biligame.com", "biligame.com", "bo3.gg", "gol.gg", "gamesoflegends.com",
            "gettyimages.com", "miraheze.org",
            "tvguide.com", "prestigeonline.com", "chinesemov.com", "guinnessworldrecords.com",
            "chineseofchicago.com", "ali213.net", "gl.ali213.net", "getesports.net",
            "medium.com", "esports.net",
            "reddit.com", "redd.it", "tavaresfl.gov",
            "takemeback.to", "gettyimages.no", "gettyimages.", "alamy.com",
            "viberate.com", "rottentomatoes.com",
            "te5.com", "chinaz.com", "58pic.com", "699pic.com", "qiantu.com", "nipic.com"
    );
    private final RestClient restClient;
    private final String apiKey;

    public LlmContextSearchTool(String apiKey) {
        this.apiKey = apiKey;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(TIMEOUT_MS);
        factory.setReadTimeout(TIMEOUT_MS);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    @Tool(description = "Search the web and return LLM-friendly structured context using Tavily. " +
            "Use this for fact-checking and concise web-grounded context.")
    public String searchLlmContext(
            @ToolParam(description = "Search query, preferably in English for best results") String query) {
        return searchInternal(query, List.of());
    }

    /**
     * 面向「可交付 PDF 专题报告」的检索：压低弹幕/短视频等噪声域。
     */
    public String searchForProfilePdfReport(String query) {
        return searchInternal(query, PROFILE_PDF_EXCLUDE_DOMAINS);
    }

    private String searchInternal(String query, List<String> excludeDomains) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("api_key", apiKey);
            body.put("query", query);
            body.put("search_depth", "advanced");
            body.put("topic", "general");
            body.put("max_results", 5);
            body.put("include_answer", true);
            if (excludeDomains != null && !excludeDomains.isEmpty()) {
                body.put("exclude_domains", excludeDomains);
            }

            JsonNode response = restClient.post()
                    .uri("https://api.tavily.com/search")
                    .header("Content-Type", "application/json")
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);

            if (response == null) return "No results found for: " + query;

            String answer = response.path("answer").asText("").trim();
            answer = filterProfilePdfAggregateAnswer(answer, query);
            JsonNode results = response.path("results");
            List<String> items = new ArrayList<>();
            if (results.isArray() && !results.isEmpty()) {
                int count = 0;
                for (JsonNode item : results) {
                    if (count++ >= 5) break;
                    String title = item.path("title").asText("").trim();
                    String snippet = item.path("content").asText("").trim();
                    String link = item.path("url").asText("").trim();
                    snippet = sanitizeSearchSnippet(snippet);
                    if (isProfilePdfJunkSnippet(snippet, title)) {
                        snippet = "";
                    }
                    if (isLowQualityResultLink(link, snippet, query)) {
                        continue;
                    }
                    if (!title.isBlank() || !snippet.isBlank() || !link.isBlank()) {
                        items.add(formatSourceLine(title, snippet, link));
                    }
                }
            }

            StringBuilder sb = new StringBuilder();
            if (StringUtils.hasText(answer)) {
                sb.append(answer.trim());
            }
            if (!items.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append("\n\n");
                }
                sb.append("参考来源：\n");
                sb.append(String.join("\n", items));
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return "Error in LLM context search: " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private static boolean isLowQualityResultLink(String link, String snippet, String query) {
        if (!StringUtils.hasText(link)) return false;
        String l = link.toLowerCase();
        for (String d : PROFILE_PDF_EXCLUDE_DOMAINS) {
            if (l.contains(d)) return true;
        }
        if (FigureProfileRules.isFigureProfilePdf(query) && l.contains("bilibili.com/video")) {
            return true;
        }
        if (FigureProfileRules.isFigureProfilePdf(query) && l.contains("smzdm.com")) {
            return true;
        }
        return false;
    }

    /**
     * Tavily 聚合答案里常混入无关资讯段，人物专题需按段剔除。
     */
    private static String filterProfilePdfAggregateAnswer(String answer, String query) {
        if (!StringUtils.hasText(answer)) {
            return "";
        }
        if (query == null || !FigureProfileRules.isFigureProfilePdf(query.trim())) {
            return answer.trim();
        }
        String[] paras = answer.split("\n\n+");
        List<String> kept = new ArrayList<>();
        for (String p : paras) {
            String t = p.trim();
            if (t.isEmpty()) {
                continue;
            }
            if (isProfilePdfJunkParagraph(t)) {
                continue;
            }
            if (isEsportsProfileQuery(query) && isOffTopicEsportsFluff(t, query)) {
                continue;
            }
            kept.add(p);
        }
        return String.join("\n\n", kept).trim();
    }

    private static boolean isEsportsProfileQuery(String q) {
        if (q == null) {
            return false;
        }
        String t = q.trim();
        return FigureProfileRules.isFigureProfilePdf(t) && FigureProfileRules.isEsportsTopic(t);
    }

    /**
     * 与主题人物无关的电竞圈八卦快讯、数码通稿等，易污染人物专题，整段丢弃。
     */
    private static boolean isOffTopicEsportsFluff(String para, String query) {
        String q = query == null ? "" : query.toLowerCase();
        String pl = para.toLowerCase();
        boolean mentionsTheShy = pl.contains("theshy") || pl.contains("the shy") || para.contains("姜承");
        boolean jay = q.contains("周杰伦") || q.contains("jay");
        if (jay) {
            return false;
        }
        if (mentionsTheShy) {
            return false;
        }
        if (q.contains("theshy") || q.contains("姜承") || q.contains("the shy")) {
            int noise = 0;
            if (para.contains("宁王") && para.contains("吐槽")) {
                noise++;
            }
            if (para.contains("Uzi") || para.contains("乌兹")) {
                noise++;
            }
            if (para.contains("EDG") && para.contains("锐评")) {
                noise++;
            }
            if (para.contains("BLG") && para.contains("连胜")) {
                noise++;
            }
            if (para.contains("Gala") && (para.contains("粉丝") || para.contains("现场"))) {
                noise++;
            }
            if (noise >= 1 && para.length() < 400) {
                return true;
            }
        }
        if (Pattern.compile("(?i)REDMI|首销\\s*\\d+\\s*小时|AI日报|Seed3D|字节跳动.*3D", Pattern.CASE_INSENSITIVE)
                .matcher(para).find()) {
            return true;
        }
        return false;
    }

    private static boolean isProfilePdfJunkParagraph(String t) {
        if (t.length() < 500 && Pattern.compile("预约游戏|关注.*微信|猫娘|公众号引流|微信号", Pattern.CASE_INSENSITIVE)
                .matcher(t).find()) {
            return true;
        }
        if (isProfilePdfJunkSnippet(t, null)) {
            return t.length() < 500;
        }
        if (t.contains("#") && t.contains("哔哩哔哩") && t.length() < 220) {
            return true;
        }
        return false;
    }

    private static boolean isProfilePdfJunkSnippet(String snippet, String title) {
        if (!StringUtils.hasText(snippet)) {
            return false;
        }
        if (Pattern.compile("图片尺寸\\s*[:：]?\\s*\\d+", Pattern.CASE_INSENSITIVE).matcher(snippet).find()) {
            return true;
        }
        if (snippet.length() < 200 && Pattern.compile("(?i)REDMI|首销|AI日报|Seed3D|预约.*微信").matcher(snippet).find()) {
            return true;
        }
        if (snippet.length() < 120 && title != null
                && Pattern.compile("(?i)尺寸|px|分辨率").matcher(snippet + title).find()
                && snippet.contains("x")) {
            return true;
        }
        return false;
    }

    private static String sanitizeSearchSnippet(String snippet) {
        if (!StringUtils.hasText(snippet)) {
            return "";
        }
        String s = snippet.replace('\r', ' ').trim();
        String lower = s.toLowerCase();
        // 常见整页抓取噪声：Cookie/隐私/导航，避免灌进对话
        if (lower.contains("strictly necessary cookies")
                || lower.contains("privacy preference center")
                || lower.contains("we value your privacy")
                || lower.contains("reject all")
                || lower.contains("user id:") && lower.contains("preferences")) {
            return "";
        }
        if ((s.contains("首页") || s.contains("上一页")) && (s.contains("下一页") || s.contains("末页"))) {
            return "";
        }
        if (s.contains("跳到导航") || s.contains("跳到搜索") || s.contains("页面贡献者") || s.contains("+关注")
                || s.contains("请另换一个") || s.contains("弹幕礼仪") || s.contains("Sign In")
                || s.contains("Schedule and Live") || s.contains("短 刷 阅 编 历")) {
            return "";
        }
        if (java.util.regex.Pattern.compile("Image\\s+\\d+\\s*:", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(s).find()) {
            return "";
        }
        if (Pattern.compile("图片尺寸\\s*[:：]?\\s*\\d+", Pattern.CASE_INSENSITIVE).matcher(s).find()) {
            return "";
        }
        if (s.length() < 200 && s.contains("#") && s.contains("哔哩哔哩")) {
            return "";
        }
        if (lower.contains("press enter or click to view image")) {
            return "";
        }
        if (s.contains("我挨打了作文") || s.contains("作文600字") || s.contains("北大前校长")) {
            return "";
        }
        if (lower.contains("alamy logo") || lower.contains("create an account to use")
                || lower.contains("join the newsletter") || lower.contains("browse the largest digital archive")
                || lower.contains("columns") && lower.contains("guides") && lower.contains("rotten")) {
            return "";
        }
        int max = 420;
        if (s.length() > 280) {
            long cjk = s.codePoints().filter(cp -> cp >= 0x4E00 && cp <= 0x9FFF).count();
            if (cjk < 12 && (lower.contains("s-tier") || lower.contains("tournament")
                    || lower.contains("reached ") || lower.contains("all-pro")
                    || lower.contains("leaguepedia") || lower.contains("liquipedia"))) {
                return "";
            }
        }
        if (s.length() > max) {
            return s.substring(0, max) + "…";
        }
        return s;
    }

    private static String formatSourceLine(String title, String snippet, String link) {
        StringBuilder line = new StringBuilder();
        if (StringUtils.hasText(title)) {
            line.append("- ").append(title.trim());
        } else if (StringUtils.hasText(link)) {
            line.append("- ").append(link);
        }
        if (StringUtils.hasText(snippet)) {
            if (line.length() > 0) {
                line.append("：");
            }
            line.append(snippet.trim());
        }
        if (StringUtils.hasText(link) && (line.length() == 0 || !line.toString().contains(link))) {
            if (line.length() > 0) {
                line.append(" ");
            }
            line.append(link.trim());
        }
        return line.toString();
    }
}
