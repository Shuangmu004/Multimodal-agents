package com.lin.aiagent.orchestration.executor;

import com.lin.aiagent.orchestration.context.TaskContext;
import com.lin.aiagent.orchestration.model.TaskType;
import com.lin.aiagent.integration.tools.AmapPlacesSearchTool;
import com.lin.aiagent.integration.tools.LlmContextSearchTool;
import com.lin.aiagent.integration.tools.NewsSearchTool;
import com.lin.aiagent.integration.tools.WebSearchTool;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
@Slf4j
public class ResearchExecutor {

    private static final Pattern URL_PATTERN = Pattern.compile("https?://[^\\s,\\]\\)\\\"]+");
    /** 检索后「整理成中文」的 LLM 调用不设超时时会拖住编排数分钟；与 WebSearch 15s×2 叠加后仍可控 */
    private static final long LLM_SUMMARIZE_TIMEOUT_SEC = 75L;
    /** 送入摘要模型的网页原文上限，避免超长页面（图库站 Cookie 文案等）撑爆上下文 */
    private static final int MAX_RAW_CHARS_FOR_SUMMARY = 14_000;

    /** Tavily 等网页检索结果润色为中文报告：长文结构 */
    private static final String SYSTEM_POLISH_LONG_PDF = """
            你是一名专业中文写作者与编辑。下方「检索与摘录」可能为英文、中英混杂或网页摘要。请**只输出简体中文**（人名、校名、专有名词可保留英文，必要时括注原文）。

            格式与内容要求：
            1. 使用 Markdown，用二级标题 `##` 组织全文，不得使用一级标题 `#`。建议包含：概览；历史与定位或背景；学科布局与科研特色；国际声誉、代表成果或近期亮点（按需合并）；小结与展望（可简要）；最后一节固定为 `## 参考来源`。
            2. 各节内分段阐述，每段 2～5 句，逻辑清楚，**禁止**用一两句英文敷衍替代整份报告。
            3. 事实仅根据所给材料归纳，不编造数据；材料不足时如实说明。
            4. 「## 参考来源」中列出文内依据的网页，使用「- [简述或站点名](url)」每行一条，可去重；勿把长段英文抄进链接说明。
            5. 不要输出「以下是根据检索」「好的，我来」等元话语；不要 Cookie、页脚、导航类无效文字。
            """;

    /** 一般检索类：中等长度中文答复 */
    private static final String SYSTEM_POLISH_SHORT_SEARCH = """
            你是中文信息整理助手。下方材料可能含英文网页摘要。请**只输出简体中文**，用 Markdown 排版。

            要求：
            1. 用二级标题 `##` 分 2～4 部分（如：核心结论、关键信息、参考来源），不用一级标题 `#`。
            2. 正文视材料量控制在约 400～1200 字，分段清晰；勿大段照抄英文，应转化为通顺中文；专有名词可夹注英文。
            3. 末节 `## 参考来源` 用「- [简述](url)」列出重要链接。
            4. 不编造事实；材料不足时说明局限。
            """;

    private final NewsSearchTool newsSearchTool;
    private final WebSearchTool webSearchTool;
    private final LlmContextSearchTool llmContextSearchTool;
    private final AmapPlacesSearchTool amapPlacesSearchTool;
    private final ChatClient chatClient;

    public ResearchExecutor(NewsSearchTool newsSearchTool,
                            WebSearchTool webSearchTool,
                            LlmContextSearchTool llmContextSearchTool,
                            AmapPlacesSearchTool amapPlacesSearchTool,
                            ChatModel dashscopeChatModel) {
        this.newsSearchTool = newsSearchTool;
        this.webSearchTool = webSearchTool;
        this.llmContextSearchTool = llmContextSearchTool;
        this.amapPlacesSearchTool = amapPlacesSearchTool;
        this.chatClient = ChatClient.builder(dashscopeChatModel).build();
    }

    public void execute(TaskContext context) {
        TaskType taskType = context.getTaskType();
        if (taskType == null) {
            taskType = TaskType.UNKNOWN;
        }
        String query = context.getUserQuery() == null ? "" : context.getUserQuery().trim();
        String summary;

        if (taskType == TaskType.NEWS) {
            String raw = newsSearchTool.searchNews(query);
            summary = summarizeNewsInChinese(query, raw);
        } else if (taskType == TaskType.IMAGE_SEARCH) {
            String raw = webSearchTool.searchWeb(query);
            summary = summarizeImageSearchCompanionInChinese(query, clipRawForSummary(raw));
        } else if (taskType == TaskType.MAP) {
            summary = amapPlacesSearchTool.searchMapAnswer(query);
        } else if (taskType == TaskType.MULTIMODAL_VERIFY) {
            summary = webSearchTool.searchWeb(query);
        } else if (taskType == TaskType.PDF_REPORT || taskType == TaskType.PDF_REPORT_WITH_IMAGES) {
            summary = llmContextSearchTool.searchForProfilePdfReport(effectiveResearchQuery(context, query));
        } else if (taskType == TaskType.SEARCH) {
            summary = llmContextSearchTool.searchLlmContext(effectiveResearchQuery(context, query));
        } else {
            summary = context.getResearchSummary();
        }

        if (shouldPolishWebResearchInChinese(taskType, summary)) {
            String polished = formatWebResearchInChinese(query, summary, taskType);
            if (StringUtils.hasText(polished)) {
                summary = polished;
            }
        }

        context.setResearchSummary(summary);
        if (summary != null) {
            context.setSourceUrls(extractUrls(summary));
            context.setOrchestrationBrief(appendBrief(context.getOrchestrationBrief(), "research"));
        }
    }

    /**
     * 将 PlanningAgent 给出的 2～3 条检索词与原始问题合并，提高「人物/主题类 PDF」召回相关性
     * （单独用用户短句检索容易混入泛化 PDF 工具页）。
     */
    private static String effectiveResearchQuery(TaskContext context, String userQuery) {
        List<String> planned = context.getSearchQueries();
        if (planned == null || planned.isEmpty()) {
            return userQuery;
        }
        StringBuilder sb = new StringBuilder();
        int n = Math.min(3, planned.size());
        for (int i = 0; i < n; i++) {
            String p = planned.get(i) == null ? "" : planned.get(i).trim();
            if (p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(p);
        }
        if (sb.length() == 0) {
            return userQuery;
        }
        sb.append(" | 用户需求：").append(userQuery == null ? "" : userQuery.trim());
        return sb.toString();
    }

    private static String clipRawForSummary(String raw) {
        if (raw == null || raw.isBlank()) {
            return raw;
        }
        if (raw.length() <= MAX_RAW_CHARS_FOR_SUMMARY) {
            return raw;
        }
        return raw.substring(0, MAX_RAW_CHARS_FOR_SUMMARY) + "\n…(网页原文已截断，仅用于摘要)";
    }

    private static boolean shouldPolishWebResearchInChinese(TaskType taskType, String summary) {
        if (taskType != TaskType.SEARCH && taskType != TaskType.PDF_REPORT && taskType != TaskType.PDF_REPORT_WITH_IMAGES) {
            return false;
        }
        if (!StringUtils.hasText(summary)) {
            return false;
        }
        String s = summary.trim();
        return !s.startsWith("Error") && !s.startsWith("No results") && !s.startsWith("No news") && !s.startsWith("未检索到");
    }

    /**
     * 将 Tavily/网页检索结果润色为结构化中文 Markdown，避免直接展示英文聚合句或杂乱摘录。
     */
    private String formatWebResearchInChinese(String userQuery, String raw, TaskType taskType) {
        String clipped = clipRawForSummary(raw);
        if (!StringUtils.hasText(clipped)) {
            return null;
        }
        boolean longForm = taskType == TaskType.PDF_REPORT || taskType == TaskType.PDF_REPORT_WITH_IMAGES;
        String system = longForm ? SYSTEM_POLISH_LONG_PDF : SYSTEM_POLISH_SHORT_SEARCH;
        String result = callSummarizeLlm("web_research_zh", () -> chatClient.prompt()
                .system(system)
                .user("用户原问题：\n" + (userQuery == null ? "" : userQuery.trim()) + "\n\n检索与摘录原文：\n" + clipped)
                .call()
                .content());
        if (StringUtils.hasText(result)) {
            return result.replaceAll("(?m)^#{7,}\\s+", "## ").trim();
        }
        return null;
    }

    private String callSummarizeLlm(String label, Supplier<String> call) {
        try {
            return CompletableFuture.supplyAsync(call::get)
                    .get(LLM_SUMMARIZE_TIMEOUT_SEC, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            log.warn("[ResearchExecutor] {} timed out after {}s, using raw retrieval text", label, LLM_SUMMARIZE_TIMEOUT_SEC);
            return null;
        } catch (Exception e) {
            log.warn("[ResearchExecutor] {} failed: {}", label, e.getMessage());
            return null;
        }
    }

    /**
     * 搜图场景：用户主要看配图，检索正文只作极短陪衬；严禁把 Cookie/导航/图库列表原文搬进答案。
     */
    private String summarizeImageSearchCompanionInChinese(String query, String rawContent) {
        if (!StringUtils.hasText(rawContent) || rawContent.startsWith("No results") || rawContent.startsWith("Error")) {
            return rawContent;
        }
        String result = callSummarizeLlm("image_search_companion", () -> chatClient.prompt()
                .system("""
                        用户正在「找图/搜照片」，配图由系统另一条链路提供。你只根据下方检索摘录写**极短中文陪衬**（严格≤120字，1段）。
                        要求：
                        1. 用一两句话说明主题或推荐用户去哪些类型的图库站浏览即可；不要列举长清单。
                        2. 禁止输出英文段落、禁止复述 Cookie/隐私/页脚/导航/「Accept All」类文案、禁止照抄检索里的图片标题枚举。
                        3. 若摘录主要是网站导航或杂质，只输出一句：下面为系统核验过的配图，可直接浏览。
                        4. 不要 # 标题、不要「以下是」等前缀。
                        """)
                .user("用户问题：" + query + "\n\n检索摘录：\n" + rawContent)
                .call()
                .content());
        if (StringUtils.hasText(result)) {
            return result.replaceAll("(?m)^#{1,6}\\s+", "").trim();
        }
        return "下面为系统检索并核验过的配图，可直接查看。";
    }

    /**
     * 将 webSearch 原始结果用 LLM 整理为简洁中文介绍（用于增强出图模式的文字部分）。
     */
    private String summarizeIntroInChinese(String query, String rawContent) {
        if (!StringUtils.hasText(rawContent) || rawContent.startsWith("No results") || rawContent.startsWith("Error")) {
            return rawContent;
        }
        String clipped = clipRawForSummary(rawContent);
        String result = callSummarizeLlm("intro_summarize", () -> chatClient.prompt()
                .system("""
                        你是简洁的中文百科助手。根据检索内容，用自然流畅的中文介绍用户查询的主题。
                        要求：
                        1. 控制在300字以内，分2-3段，每段突出一个重点（如历史、特点、现状）。
                        2. 语言简洁、客观、准确；不要使用标题符号（#）、不要列举链接。
                        3. 只输出正文段落，不要加"以下是介绍："等前缀。
                        """)
                .user("用户问题：" + query + "\n\n检索内容：\n" + clipped)
                .call()
                .content());
        if (StringUtils.hasText(result)) {
            return result.replaceAll("(?m)^#{1,6}\\s+", "").trim();
        }
        return clipped.length() < rawContent.length() ? clipped : rawContent;
    }

    /**
     * 将 NewsSearchTool 的原始英文新闻结果用 LLM 整理为中文摘要，保留链接。
     */
    private String summarizeNewsInChinese(String query, String rawNews) {
        if (!StringUtils.hasText(rawNews) || rawNews.startsWith("No news") || rawNews.startsWith("未检索到")) {
            return rawNews;
        }
        String result = callSummarizeLlm("news_summarize", () -> chatClient.prompt()
                .system("""
                        你是新闻整理助手。将下方检索到的新闻整理为中文摘要，要求：
                        1. 用中文介绍每条新闻的核心内容（1-2句），保留原文链接（用 Markdown 格式 [标题](url)）。
                        2. 每条新闻之间用空行分隔，用 "- " 开头，不要使用 # 标题符号。
                        3. 如新闻为英文，翻译为中文介绍；如本身是中文，直接使用。
                        4. 保留检索时间信息行（> 开头的那行），原样放在最前面。
                        5. 最多整理5条，按时间从新到旧排列。
                        6. 严禁使用 # ## ### 等标题符号。
                        """)
                .user("用户问题：" + query + "\n\n原始检索结果：\n" + rawNews)
                .call()
                .content());
        if (StringUtils.hasText(result)) {
            result = result.replaceAll("(?m)^#{1,6}\\s+", "");
            return result.trim();
        }
        return rawNews;
    }

    private String appendBrief(String oldValue, String stage) {
        if (oldValue == null || oldValue.isBlank()) {
            return stage;
        }
        return oldValue + " -> " + stage;
    }

    private List<String> extractUrls(String text) {
        List<String> urls = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return urls;
        }
        Matcher matcher = URL_PATTERN.matcher(text);
        while (matcher.find()) {
            String url = matcher.group().trim();
            if (!url.isEmpty() && !urls.contains(url)) {
                urls.add(url);
            }
        }
        return urls;
    }
}
