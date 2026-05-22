package com.lin.aiagent.orchestration.routing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.aiagent.orchestration.context.TaskContext;
import com.lin.aiagent.orchestration.model.TaskType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 入口轻量意图路由：一次快模型调用产出 task_kind 与可选配图张数，失败则由 {@link com.lin.aiagent.orchestration.planner.TaskPlanner} 规则兜底。
 */
@Component
@Slf4j
public class IntentRouter {

    private static final String ROUTER_SYSTEM = """
            你是请求分类路由模块。只做分类，不回答用户问题。
            只输出一个 JSON 对象，键名与下面示例一致，不要 markdown 代码块，不要任何解释文字。

            task_kind 必须是下列之一（大写英文）：
            CHAT, SEARCH, NEWS, IMAGE_SEARCH, IMAGE_VERIFY, PDF_REPORT, PDF_REPORT_WITH_IMAGES, MAP, MULTIMODAL_VERIFY, UNKNOWN

            字段：
            - task_kind: 字符串，上表之一
            - image_count_hint: 整数或 null。仅当用户明确要若干「张」图/照片时填写正整数，否则 null
            - confidence: 0 到 1 的小数
            - reason: 不超过 60 个汉字的简短分类理由

            分类指引（摘要）：
            - 闲聊、无需检索与出图：CHAT
            - 查资料、问事实、网页搜索但不强调找图：SEARCH
            - 今日/热点/新闻资讯：NEWS
            - 找图、搜图、照片、壁纸、头像、配图、N张图：IMAGE_SEARCH（有数字则填 image_count_hint）
            - 鉴定/核验用户给出的图片：IMAGE_VERIFY
            - 生成 PDF/报告且不要配图：PDF_REPORT
            - 生成带插图或明确要图文的报告/PDF：PDF_REPORT_WITH_IMAGES
            - 地图、导航、附近、路线：MAP
            - 某学校/校区/商圈「麦当劳/肯德基/餐厅在哪、最近一家、怎么走」等地点/POI 问题：必须选 MAP，不要选 SEARCH（避免只搜到无关网页/PDF）
            - 用户已上传图片且问图中内容/是谁/描述图：MULTIMODAL_VERIFY（若当前消息未说明已上传图，则不要选此项）
            """;

    private final ChatClient chatClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final boolean enabled;
    private final double confidenceThreshold;

    public IntentRouter(ChatModel dashscopeChatModel,
                        @Value("${lin.agent.intent-router.enabled:true}") boolean enabled,
                        @Value("${lin.agent.intent-router.confidence-threshold:0.4}") double confidenceThreshold) {
        this.chatClient = ChatClient.builder(dashscopeChatModel).build();
        this.enabled = enabled;
        this.confidenceThreshold = confidenceThreshold;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public double getConfidenceThreshold() {
        return confidenceThreshold;
    }

    /**
     * pureText、已带图 URL 的会话等场景不调用路由，交给规则或其它链路。
     */
    public Optional<IntentRoutingResult> classify(TaskContext context) {
        if (!enabled || context == null || !StringUtils.hasText(context.getUserQuery())) {
            return Optional.empty();
        }
        if (context.isPureText()) {
            return Optional.empty();
        }
        if (StringUtils.hasText(context.getImageUrl())) {
            return Optional.empty();
        }

        String userPayload = """
                用户输入：
                %s

                系统标志：enhanced_image_suggest=%s, smart_decision=%s
                """.formatted(
                context.getUserQuery().trim().replace("\r", " "),
                context.isEnhancedImage(),
                context.isSmartDecision());

        try {
            String raw = chatClient.prompt()
                    .system(ROUTER_SYSTEM)
                    .user(userPayload)
                    .call()
                    .content();
            if (!StringUtils.hasText(raw)) {
                return Optional.empty();
            }
            String json = extractJsonObject(raw.trim());
            JsonNode node = objectMapper.readTree(json);
            String kind = node.path("task_kind").asText("").trim();
            if (kind.isEmpty()) {
                return Optional.empty();
            }
            double conf = node.path("confidence").asDouble(0);
            Integer hint = null;
            if (node.hasNonNull("image_count_hint") && node.get("image_count_hint").isNumber()) {
                int v = node.get("image_count_hint").asInt();
                if (v > 0) {
                    hint = v;
                }
            }
            String reason = node.path("reason").asText("").trim();
            return Optional.of(new IntentRoutingResult(kind, hint, conf, reason));
        } catch (Exception e) {
            log.warn("[IntentRouter] classify failed, fallback to rules: {}", e.getMessage());
            return Optional.empty();
        }
    }

    static String extractJsonObject(String raw) {
        Pattern fence = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)```", Pattern.CASE_INSENSITIVE);
        Matcher m = fence.matcher(raw);
        if (m.find()) {
            return m.group(1).trim();
        }
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return raw.substring(start, end + 1);
        }
        return raw;
    }

    public static Optional<TaskType> parseTaskKind(String kind) {
        if (kind == null || kind.isBlank()) {
            return Optional.empty();
        }
        String normalized = kind.trim().toUpperCase().replace('-', '_');
        try {
            return Optional.of(TaskType.valueOf(normalized));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
