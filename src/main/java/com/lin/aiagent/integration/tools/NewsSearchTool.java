package com.lin.aiagent.integration.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.lin.aiagent.service.RetrievalEnhancerService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 新闻搜索工具（基于 Tavily API）
 */
public class NewsSearchTool {

    private static final int TIMEOUT_MS = 15000;
    private static final ZoneId ZONE_SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TS_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final Pattern TODAY_PATTERN = Pattern.compile("(今日|今天|當天|当天|today|latest today|breaking today)", Pattern.CASE_INSENSITIVE);
    private static final Pattern YESTERDAY_PATTERN = Pattern.compile("(昨日|昨天|yesterday)", Pattern.CASE_INSENSITIVE);
    private static final Pattern RECENT_THREE_DAYS_PATTERN = Pattern.compile("(最近三天|近三天|三天内|三天內|last\\s*3\\s*days|past\\s*3\\s*days|recent\\s*3\\s*days)", Pattern.CASE_INSENSITIVE);
    private static final Pattern RECENT_WEEK_PATTERN = Pattern.compile("(最近一周|近一周|最近7天|近7天|last\\s*7\\s*days|past\\s*week|recent\\s*week)", Pattern.CASE_INSENSITIVE);

    private final RestClient restClient;
    private final String apiKey;
    private final RetrievalEnhancerService retrievalEnhancerService;

    public NewsSearchTool(String apiKey, RetrievalEnhancerService retrievalEnhancerService) {
        this.apiKey = apiKey;
        this.retrievalEnhancerService = retrievalEnhancerService;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(TIMEOUT_MS);
        requestFactory.setReadTimeout(TIMEOUT_MS);
        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }

    @Tool(description = "Search for the latest news articles using Tavily. " +
            "ONLY call this tool for hot topics, breaking news, latest developments, and time-sensitive information.")
    public String searchNews(
            @ToolParam(description = "News search query keyword, preferably in English for better coverage") String query) {
        TimeIntent intent = resolveTimeIntent(query);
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

        actualQuery = buildAnchoredQuery(query, actualQuery, intent);

        try {
            String result = searchNewsWithQuery(query, actualQuery, intent);
            if (!result.startsWith("No news found")
                    && !result.startsWith("未检索到符合时间范围")
                    || actualQuery.equals(query)) {
                return result;
            }
            String fallbackQuery = buildAnchoredQuery(query, query, intent);
            return searchNewsWithQuery(query, fallbackQuery, intent);
        } catch (Exception e) {
            if (!actualQuery.equals(query)) {
                try {
                    String fallbackQuery = buildAnchoredQuery(query, query, intent);
                    return searchNewsWithQuery(query, fallbackQuery, intent);
                } catch (Exception ignored) {
                    // ignore fallback exception
                }
            }
            return "Error searching news: " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private String searchNewsWithQuery(String originalQuery, String actualQuery, TimeIntent intent) {
        JsonNode response = restClient.post()
                .uri("https://api.tavily.com/search")
                .header("Content-Type", "application/json")
                .body(Map.of(
                        "api_key", apiKey,
                        "query", actualQuery,
                        "search_depth", "advanced",
                        "topic", "news",
                        "max_results", 10,
                        "include_answer", true
                ))
                .retrieve()
                .body(JsonNode.class);

        if (response == null) return "No news found for: " + originalQuery;

        JsonNode results = response.path("results");
        if (!results.isArray() || results.isEmpty()) {
            return "No news found for: " + originalQuery;
        }

        List<NewsItem> allItems = new ArrayList<>();
        for (JsonNode item : results) {
            String title = item.path("title").asText("");
            String snippet = item.path("content").asText("");
            String link = item.path("url").asText("");
            String date = item.path("published_date").asText("");
            String source = item.path("source").asText("");
            allItems.add(new NewsItem(title, snippet, link, date, source, parsePublishedDate(date)));
        }

        List<NewsItem> filtered = new ArrayList<>(allItems);
        Optional<DateRange> rangeOpt = resolveDateRange(intent);

        if (rangeOpt.isPresent()) {
            DateRange range = rangeOpt.get();
            filtered = allItems.stream()
                    .filter(n -> n.publishedAt().isPresent())
                    .filter(n -> isWithinRange(n.publishedAt().get(), range))
                    .toList();
            if (filtered.size() < 3) {
                // 精确日期结果不足3条：Tavily 索引通常滞后1-2天，自动降级为最近可用结果
                filtered = allItems.stream()
                        .sorted(Comparator.comparing(
                                (NewsItem n) -> n.publishedAt().orElse(OffsetDateTime.MIN)
                        ).reversed())
                        .limit(5)
                        .toList();
                if (filtered.isEmpty()) {
                    return buildNoResultMessage(range);
                }
                String earliest = filtered.stream()
                        .filter(n -> n.publishedAt().isPresent())
                        .map(n -> n.publishedAt().get().atZoneSameInstant(ZONE_SHANGHAI).toLocalDate().toString())
                        .max(Comparator.naturalOrder()).orElse("未知");
                rangeOpt = Optional.of(new DateRange(range.from(), range.to(),
                        range.label() + "（未检索到精确日期结果，以下为最近可用新闻，最新至 " + earliest + "）"));
            }
        }

        filtered = filtered.stream()
                .sorted(Comparator.comparing(
                        (NewsItem n) -> n.publishedAt().orElse(OffsetDateTime.MIN)
                ).reversed())
                .limit(5)
                .toList();

        if (filtered.isEmpty()) {
            return "No news found for: " + originalQuery;
        }

        List<String> articles = new ArrayList<>();
        for (NewsItem item : filtered) {
            StringBuilder sb = new StringBuilder();
            // Title as bold link (no # headings)
            String titleText = item.title().isBlank() ? "（无标题）" : item.title();
            if (!item.link().isBlank()) {
                sb.append("**[").append(titleText).append("](").append(item.link()).append(")**\n");
            } else {
                sb.append("**").append(titleText).append("**\n");
            }
            // Meta line: source + date
            String dateStr = formatReadableDate(item.publishedAt(), item.publishedRaw());
            if (!item.source().isBlank() || !dateStr.isBlank()) {
                sb.append("**");
                if (!item.source().isBlank()) sb.append(item.source());
                if (!item.source().isBlank() && !dateStr.isBlank()) sb.append(" · ");
                if (!dateStr.isBlank()) sb.append(dateStr);
                sb.append("**\n\n");
            }
            // Snippet: clean and truncate
            if (!item.snippet().isBlank()) {
                String snippet = cleanSnippet(item.snippet());
                if (!snippet.isBlank()) sb.append(snippet).append("\n");
            }
            articles.add(sb.toString().trim());
        }

        String now = LocalDateTime.now(ZONE_SHANGHAI).format(TS_FORMATTER);
        StringBuilder out = new StringBuilder();
        out.append("> 🔍 新闻检索时间：").append(now);
        rangeOpt.ifPresent(range -> out.append("　日期范围：").append(range.label()));
        out.append("\n\n");
        out.append(String.join("\n\n---\n\n", articles));
        return out.toString();
    }

    private TimeIntent resolveTimeIntent(String query) {
        if (!StringUtils.hasText(query)) {
            return TimeIntent.NONE;
        }
        if (TODAY_PATTERN.matcher(query).find()) {
            return TimeIntent.TODAY;
        }
        if (YESTERDAY_PATTERN.matcher(query).find()) {
            return TimeIntent.YESTERDAY;
        }
        if (RECENT_THREE_DAYS_PATTERN.matcher(query).find()) {
            return TimeIntent.RECENT_3_DAYS;
        }
        if (RECENT_WEEK_PATTERN.matcher(query).find()) {
            return TimeIntent.RECENT_7_DAYS;
        }
        return TimeIntent.NONE;
    }

    private String buildAnchoredQuery(String originalQuery, String rewrittenQuery, TimeIntent intent) {
        String base = StringUtils.hasText(rewrittenQuery) ? rewrittenQuery : originalQuery;
        Optional<DateRange> rangeOpt = resolveDateRange(intent);
        if (rangeOpt.isEmpty()) {
            return base;
        }
        DateRange range = rangeOpt.get();
        return base + " from " + range.from() + " to " + range.to();
    }

    private Optional<DateRange> resolveDateRange(TimeIntent intent) {
        LocalDate today = ZonedDateTime.now(ZONE_SHANGHAI).toLocalDate();
        return switch (intent) {
            case TODAY -> Optional.of(new DateRange(today, today, "仅今天"));
            case YESTERDAY -> {
                LocalDate yesterday = today.minusDays(1);
                yield Optional.of(new DateRange(yesterday, yesterday, "仅昨天"));
            }
            case RECENT_3_DAYS -> Optional.of(new DateRange(today.minusDays(2), today, "最近三天"));
            case RECENT_7_DAYS -> Optional.of(new DateRange(today.minusDays(6), today, "最近一周"));
            case NONE -> Optional.empty();
        };
    }

    private boolean isWithinRange(OffsetDateTime publishedAt, DateRange range) {
        LocalDate publishDate = publishedAt.atZoneSameInstant(ZONE_SHANGHAI).toLocalDate();
        return !publishDate.isBefore(range.from()) && !publishDate.isAfter(range.to());
    }

    private String buildNoResultMessage(DateRange range) {
        if ("仅今天".equals(range.label())) {
            return "未检索到符合时间范围（今天）的新闻结果。请稍后重试，或放宽为“最近三天热点”。";
        }
        return "未检索到符合时间范围（" + range.label() + "）的新闻结果。建议稍后重试或调整关键词。";
    }

    private String formatReadableDate(Optional<OffsetDateTime> publishedAt, String raw) {
        if (publishedAt.isPresent()) {
            return publishedAt.get().atZoneSameInstant(ZONE_SHANGHAI)
                    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        }
        return raw == null ? "" : raw;
    }

    private String cleanSnippet(String raw) {
        if (raw == null || raw.isBlank()) return "";
        // Remove markdown headings (# ## ###) from scraped content
        String s = raw.replaceAll("(?m)^#{1,6}\\s+", "");
        // Remove image/video placeholders
        s = s.replaceAll("(?i)Image\\s*\\d+[:\\s]*", "");
        // Collapse whitespace and excess newlines
        s = s.replaceAll("\\s*\\n\\s*", " ").replaceAll("\\s{2,}", " ").trim();
        // Truncate to 200 chars
        if (s.length() > 200) s = s.substring(0, 200).replaceAll("\\s\\S+$", "") + "…";
        return s;
    }

    private Optional<OffsetDateTime> parsePublishedDate(String raw) {
        if (!StringUtils.hasText(raw)) {
            return Optional.empty();
        }
        // ISO-8601: "2026-04-18T01:32:00Z"
        try {
            return Optional.of(OffsetDateTime.parse(raw));
        } catch (Exception ignored) {}
        // RFC 1123 / HTTP-date: "Sat, 18 Apr 2026 01:32:00 GMT"
        try {
            return Optional.of(OffsetDateTime.parse(raw,
                    java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME));
        } catch (Exception ignored) {}
        // Date only: "2026-04-18"
        try {
            LocalDate date = LocalDate.parse(raw);
            return Optional.of(date.atStartOfDay(ZONE_SHANGHAI).toOffsetDateTime());
        } catch (Exception ignored) {}
        return Optional.empty();
    }

    private record DateRange(LocalDate from, LocalDate to, String label) {
    }

    private enum TimeIntent {
        NONE,
        TODAY,
        YESTERDAY,
        RECENT_3_DAYS,
        RECENT_7_DAYS
    }

    private record NewsItem(
            String title,
            String snippet,
            String link,
            String publishedRaw,
            String source,
            Optional<OffsetDateTime> publishedAt
    ) {
    }
}
