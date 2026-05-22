package com.lin.aiagent.orchestration.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.aiagent.orchestration.context.TaskContext;
import com.lin.aiagent.orchestration.model.TaskType;
import com.lin.aiagent.service.RetrievalEnhancerService;
import com.lin.aiagent.integration.tools.ImageSearchTool;
import com.lin.aiagent.integration.tools.VisionVerificationTool;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
@Slf4j
public class MediaExecutor {

    /** 最多搜索轮次（含初始查询） */
    private static final int MAX_SEARCH_ROUNDS = 4;
    /** 每轮需要通过的最少图片数才算成功 */
    private static final int MIN_PASS_REQUIRED = 1;
    /** 单请求期望核验张数上限，防止提示词里写「100张」拖垮工具链 */
    private static final int MAX_TARGET_VERIFIED = 12;
    private static final Pattern COUNT_ZHANG = Pattern.compile("(\\d+)\\s*张");
    private static final Pattern COUNT_ZHANG_CN = Pattern.compile("(?<![0-9])([一二三四五六七八九十两])\\s*张");

    private final ImageSearchTool imageSearchTool;
    private final VisionVerificationTool visionVerificationTool;
    private final RetrievalEnhancerService retrievalEnhancerService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public MediaExecutor(ImageSearchTool imageSearchTool,
                         VisionVerificationTool visionVerificationTool,
                         RetrievalEnhancerService retrievalEnhancerService) {
        this.imageSearchTool = imageSearchTool;
        this.visionVerificationTool = visionVerificationTool;
        this.retrievalEnhancerService = retrievalEnhancerService;
    }

    public void execute(TaskContext context) {
        if (context.isPureText() || context.getTaskType() == null) {
            return;
        }

        // 用户直接提供了图片 URL → 只鉴真，不重搜
        if (context.getImageUrl() != null && !context.getImageUrl().isBlank()) {
            String verifyResult = visionVerificationTool.verifyImages(
                    context.getImageUrl(), context.getUserQuery(), "");
            addVerifiedFromJsonLines(context, verifyResult);
            context.setOrchestrationBrief(appendBrief(context.getOrchestrationBrief(), "media"));
            return;
        }

        // 搜图 + 视觉鉴真 + 失败重试
        String query = context.getUserQuery();
        String imageTopic = extractImageTopicKeyword(query == null ? "" : query.trim());
        List<String> queryVariants = buildQueryVariants(query);

        Set<String> triedUrls = new LinkedHashSet<>();
        int passCount = 0;
        int targetVerified = resolveTargetVerifiedCount(context, query);

        for (int round = 0; round < queryVariants.size() && passCount < targetVerified; round++) {
            String currentQuery = queryVariants.get(round);
            log.info("[MediaExecutor] search round={} query='{}'", round + 1, currentQuery);

            String searchResult = imageSearchTool.searchImages(currentQuery);
            List<String> newUrls = extractOssUrls(searchResult);

            // 过滤已尝试过的 URL
            List<String> toVerify = new ArrayList<>();
            for (String u : newUrls) {
                if (!triedUrls.contains(u)) {
                    toVerify.add(u);
                    triedUrls.add(u);
                }
            }

            if (toVerify.isEmpty()) {
                log.info("[MediaExecutor] round={} no new candidates, skipping verify", round + 1);
                continue;
            }

            // 添加候选 URL
            for (String u : toVerify) {
                if (!context.getImageUrls().contains(u)) {
                    context.getImageUrls().add(u);
                }
            }

            // 视觉鉴真（用提取的主题词做鉴真 topic，避免把整段指令当主题）
            String verifyResult = visionVerificationTool.verifyImages(
                    String.join("\n", toVerify),
                    imageTopic,
                    String.join("\n", context.getVerifiedImageUrls())
            );
            int before = context.getVerifiedImageUrls().size();
            addVerifiedFromJsonLines(context, verifyResult);
            passCount = context.getVerifiedImageUrls().size();
            int gained = passCount - before;
            log.info("[MediaExecutor] round={} newPass={} totalPass={}", round + 1, gained, passCount);
        }

        if (passCount == 0) {
            log.warn("[MediaExecutor] all {} rounds exhausted, no verified image found for query='{}'",
                    queryVariants.size(), query);
        } else if (passCount < targetVerified) {
            log.info("[MediaExecutor] verified {} of target {} images for query='{}'", passCount, targetVerified, query);
        }
        context.setOrchestrationBrief(appendBrief(context.getOrchestrationBrief(), "media"));
    }

    /**
     * 从用户话术中解析期望配图数量，如「5张小猪照片」「来 3 张图」；未写数字则用较小默认值。
     */
    private static int resolveTargetVerifiedCount(TaskContext context, String query) {
        if (context != null && context.getIntentRouterImageCountHint() != null) {
            int n = context.getIntentRouterImageCountHint();
            return Math.max(MIN_PASS_REQUIRED, Math.min(n, MAX_TARGET_VERIFIED));
        }
        if (query == null || query.isBlank()) {
            return MIN_PASS_REQUIRED;
        }
        Matcher m = COUNT_ZHANG.matcher(query);
        if (m.find()) {
            try {
                int n = Integer.parseInt(m.group(1));
                return Math.max(MIN_PASS_REQUIRED, Math.min(n, MAX_TARGET_VERIFIED));
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        Matcher mCn = COUNT_ZHANG_CN.matcher(query);
        if (mCn.find()) {
            int n = chineseZhangToInt(mCn.group(1));
            if (n > 0) {
                return Math.max(MIN_PASS_REQUIRED, Math.min(n, MAX_TARGET_VERIFIED));
            }
        }
        return MIN_PASS_REQUIRED;
    }

    private static int chineseZhangToInt(String c) {
        if (c == null || c.isEmpty()) return -1;
        return switch (c) {
            case "一" -> 1;
            case "二", "两" -> 2;
            case "三" -> 3;
            case "四" -> 4;
            case "五" -> 5;
            case "六" -> 6;
            case "七" -> 7;
            case "八" -> 8;
            case "九" -> 9;
            case "十" -> 10;
            default -> -1;
        };
    }

    /** 构建 query 变体列表：主题词优先 + LLM 改写，上限 MAX_SEARCH_ROUNDS */
    private List<String> buildQueryVariants(String query) {
        List<String> variants = new ArrayList<>();
        if (query == null || query.isBlank()) return variants;

        // 长指令型 query（含"生成""PDF""导出"等）先提取图片主题词，避免把整段指令当搜图词
        String imageKeyword = extractImageTopicKeyword(query.trim());
        variants.add(imageKeyword);

        try {
            List<String> rewrites = retrievalEnhancerService.buildQueryVariants(imageKeyword);
            for (String r : rewrites) {
                if (r != null && !r.isBlank() && !variants.contains(r.trim())) {
                    variants.add(r.trim());
                }
                if (variants.size() >= MAX_SEARCH_ROUNDS) break;
            }
        } catch (Exception e) {
            log.warn("[MediaExecutor] buildQueryVariants failed: {}", e.getMessage());
        }
        // 补充英文变体
        if (variants.size() < MAX_SEARCH_ROUNDS) {
            String enQuery = imageKeyword + " photo hd";
            if (!variants.contains(enQuery)) variants.add(enQuery);
        }
        return variants.subList(0, Math.min(variants.size(), MAX_SEARCH_ROUNDS));
    }

    /**
     * 从用户 query 中提取图片搜索的核心主题词。
     * 去掉"生成PDF/报告/导出"等指令词，保留主题名词（不超过15字）。
     */
    private String extractImageTopicKeyword(String query) {
        String stripped = query
                .replaceAll("(?i)(请|帮我|生成|制作|写一?份?|搜索|查询|调研|输出|做|写|制|给我|导出为?|下载|配图)", "")
                .replaceAll("(?i)(PDF|报告|文档|文件|分析|介绍|概述|总结|手册|ppt)", "")
                .replaceAll("包含[^，。,]+|要求[^，。,]+|，.*", "")
                // 去掉虚词和连接词，保留主题名词
                .replaceAll("(一份?|关于|完整|全面|详细|综合|深入|专业|系统|全方位|的|并|且|或|及)", "")
                .replaceAll("[\\s，。、；：！？（）【】《》…—～｜,!?;:()+\\[\\]{}]", "")
                .trim();
        if (stripped.length() > 15) stripped = stripped.substring(0, 15);
        return stripped.isBlank() ? query.substring(0, Math.min(query.length(), 20)).trim() : stripped;
    }

    /** 从 ImageSearchTool 返回的文本中提取 OSS URL 列表（从 UploadedImageMeta JSON 解析） */
    private List<String> extractOssUrls(String searchResult) {
        List<String> urls = new ArrayList<>();
        if (searchResult == null || searchResult.isBlank()) return urls;
        int idx = searchResult.indexOf("UploadedImageMeta(JSON):");
        if (idx < 0) {
            log.warn("[MediaExecutor] searchResult has no UploadedImageMeta marker, raw={}", searchResult.substring(0, Math.min(searchResult.length(), 200)));
            return urls;
        }
        String json = searchResult.substring(idx + "UploadedImageMeta(JSON):".length()).trim();
        try {
            JsonNode root = objectMapper.readTree(json);
            if (!root.isArray()) return urls;
            for (JsonNode item : root) {
                String url = item.path("url").asText("").trim();
                if (!url.isEmpty()) urls.add(url);
            }
        } catch (Exception ignored) {}
        return urls;
    }

    /** 解析 verifyImages 返回的 JSONL，同时把 vision facts 作为图片描述存入 context */
    private void addVerifiedFromJsonLines(TaskContext context, String verifyResult) {
        if (verifyResult == null || verifyResult.isBlank()) return;
        for (String line : verifyResult.split("\\r?\\n")) {
            String trimmed = line == null ? "" : line.trim();
            if (trimmed.isEmpty()) continue;
            try {
                JsonNode node = objectMapper.readTree(trimmed);
                String url = node.path("url").asText("").trim();
                boolean pass = node.path("pass").asBoolean(false);
                if (!url.isEmpty() && !context.getImageUrls().contains(url)) {
                    context.getImageUrls().add(url);
                }
                if (pass && !url.isEmpty() && !context.getVerifiedImageUrls().contains(url)) {
                    context.getVerifiedImageUrls().add(url);
                    // 提取 vision 描述作为图片 caption
                    String caption = buildCaptionFromVision(node, context.getUserQuery());
                    context.putImageCaption(url, caption);
                }
            } catch (Exception ignored) {}
        }
    }

    /**
     * 从 VisionReview JSON 节点构建具体图片描述。
     * 优先用 facts（视觉可见事实），退而用 reason，最后才用笼统描述。
     */
    private String buildCaptionFromVision(JsonNode node, String query) {
        // 1. 优先使用 facts（最具体的可见内容描述），最多取前2条，用顿号连接
        JsonNode factsNode = node.path("facts");
        if (factsNode.isArray() && factsNode.size() > 0) {
            List<String> facts = new ArrayList<>();
            for (JsonNode f : factsNode) {
                String fact = f.asText("").trim();
                // 去掉末尾标点再收录，避免拼接后出现双标点
                fact = fact.replaceAll("[，。；：！？,.;:!?]+$", "").trim();
                if (!fact.isEmpty() && !fact.equals("null")) facts.add(fact);
                if (facts.size() >= 2) break;
            }
            if (!facts.isEmpty()) {
                return fixCaptionGrammar(String.join("，", facts));
            }
        }
        // 2. 使用 reason（审核说明，通常有具体内容）
        String reason = node.path("reason").asText("").trim();
        if (!reason.isEmpty() && reason.length() > 4
                && !reason.contains("model_error") && !reason.contains("parse_error")) {
            // 截取前60字，避免图注过长
            String r = reason.length() > 60 ? reason.substring(0, 60) : reason;
            return fixCaptionGrammar(r);
        }
        // 3. 退化到笼统描述
        String topic = (query != null && query.length() > 24) ? query.substring(0, 24) + "..." : query;
        return "\u4e0e[" + topic + "]\u76f8\u5173\u7684\u56fe\u7247";
    }

    /** 修补视觉模型常见输出语病：动词直接接"近"缺"靠"字等 */
    private String fixCaptionGrammar(String text) {
        if (text == null) return "";
        return text
                .replaceAll("正近([^,，。；])", "正靠近$1")
                .replaceAll("低头近([^,，。；])", "低头靠近$1")
                .replaceAll("走近([^,，。；])", "走近$1");
    }

    private String appendBrief(String oldValue, String stage) {
        if (oldValue == null || oldValue.isBlank()) return stage;
        return oldValue + " -> " + stage;
    }
}
