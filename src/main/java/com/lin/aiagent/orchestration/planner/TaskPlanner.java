package com.lin.aiagent.orchestration.planner;

import com.lin.aiagent.orchestration.context.TaskContext;
import com.lin.aiagent.orchestration.model.TaskPlan;
import com.lin.aiagent.orchestration.model.TaskType;
import com.lin.aiagent.orchestration.routing.IntentRouter;
import com.lin.aiagent.orchestration.routing.IntentRoutingResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Component
@Slf4j
public class TaskPlanner {

    private final IntentRouter intentRouter;

    public TaskPlanner(IntentRouter intentRouter) {
        this.intentRouter = intentRouter;
    }

    public TaskPlan plan(TaskContext context) {
        TaskType taskType = resolveTaskType(context);
        TaskPlan plan = new TaskPlan();
        plan.setTaskType(taskType);
        plan.setNeedSearch(needSearch(taskType));
        plan.setNeedImages(needImages(taskType, context.isPureText()));
        plan.setNeedPdf(false);
        plan.setNeedMcp(needMcp(taskType));
        plan.setSteps(buildSteps(taskType, plan));
        return plan;
    }

    /**
     * 优先 LLM 意图路由（置信度达标），否则规则分类；增强出图模式下可对 CHAT 做升级。
     */
    private TaskType resolveTaskType(TaskContext context) {
        if (context.getImageUrl() != null && !context.getImageUrl().isBlank()) {
            return TaskType.MULTIMODAL_VERIFY;
        }
        String query = normalize(context.getUserQuery());
        if (query.isBlank()) {
            return TaskType.UNKNOWN;
        }

        if (intentRouter.isEnabled()) {
            Optional<IntentRoutingResult> routed = intentRouter.classify(context);
            if (routed.isPresent() && routed.get().confidence() >= intentRouter.getConfidenceThreshold()) {
                Optional<TaskType> parsed = IntentRouter.parseTaskKind(routed.get().taskKind());
                if (parsed.isPresent()) {
                    TaskType t = parsed.get();
                    if (t != TaskType.UNKNOWN) {
                        if (t == TaskType.MULTIMODAL_VERIFY && !StringUtils.hasText(context.getImageUrl())) {
                            log.warn("[TaskPlanner] intent_router returned MULTIMODAL_VERIFY without imageUrl, using rules");
                        } else {
                            context.setIntentRouterReason(routed.get().reason());
                            if (routed.get().imageCountHint() != null) {
                                context.setIntentRouterImageCountHint(routed.get().imageCountHint());
                            }
                            log.info("[TaskPlanner] intent_router taskType={} confidence={} imageHint={} reason={}",
                                    t, routed.get().confidence(), routed.get().imageCountHint(), routed.get().reason());
                            return applyEnhancedImageUpgrade(context, query, maybeMapForLocationQuery(query, t));
                        }
                    }
                }
            }
        }

        return applyEnhancedImageUpgrade(context, query, maybeMapForLocationQuery(query, determineTaskType(context)));
    }

    /** 与原先逻辑一致：自动出图模式下，介绍类查询升级为搜图 */
    private TaskType applyEnhancedImageUpgrade(TaskContext context, String query, TaskType base) {
        if (base == TaskType.CHAT && context.isEnhancedImage()) {
            boolean explicitlyNoImage = containsAny(query,
                    "不要生成图片", "不要图片", "无需图片", "不需要图片", "纯文本", "text only", "no image", "without image", "无图", "纯文字");
            if (!explicitlyNoImage && containsAny(query, "介绍", "是什么", "有哪些", "了解", "展示", "看看")) {
                return TaskType.IMAGE_SEARCH;
            }
        }
        return base;
    }

    /**
     * 校区/商圈 + 连锁餐饮或「在哪/最近」类问题应走高德 POI（MAP），避免误走 RAG 搜到无关 PDF。
     */
    private TaskType maybeMapForLocationQuery(String query, TaskType t) {
        if (!isPoiOrCampusLocationQuery(query)) {
            return t;
        }
        if (t == TaskType.SEARCH || t == TaskType.CHAT || t == TaskType.UNKNOWN) {
            log.info("[TaskPlanner] location/POI query -> MAP (was {})", t);
            return TaskType.MAP;
        }
        return t;
    }

    private boolean isPoiOrCampusLocationQuery(String query) {
        boolean poiBrand = containsAny(query,
                "麦当劳", "肯德基", "星巴克", "必胜客", "汉堡王", "瑞幸", "奈雪", "喜茶",
                "便利店", "全家", "711", "7-11", "药店", "医院", "加油站", "停车场", "地铁口", "地铁站");
        boolean foodPlace = containsAny(query, "餐厅", "饭馆", "饭店", "美食", "奶茶", "咖啡", "快餐");
        boolean whereAbout = containsAny(query,
                "哪", "在哪", "哪里", "最近", "附近", "周边", "地址", "怎么走", "多远", "步行", "驾车", "导航", "怎么去");
        if ((poiBrand || foodPlace) && whereAbout) {
            return true;
        }
        boolean campus = containsAny(query, "校区", "大学", "学院", "高校");
        if (campus && (poiBrand || foodPlace)) {
            return true;
        }
        return campus && containsAny(query, "地铁", "公交", "站台");
    }

    private TaskType determineTaskType(TaskContext context) {
        if (context.getImageUrl() != null && !context.getImageUrl().isBlank()) {
            return TaskType.MULTIMODAL_VERIFY;
        }

        String query = normalize(context.getUserQuery());
        if (query.isBlank()) {
            return TaskType.UNKNOWN;
        }

        boolean explicitlyNoImage = containsAny(query,
                "不要生成图片", "不要图片", "无需图片", "不需要图片", "纯文本", "text only", "no image", "without image", "无图", "纯文字");
        boolean explicitlyNeedImagePdf = containsAny(query,
                "图文pdf", "图文 pdf", "带图片pdf", "带图片 pdf", "配图pdf", "配图 pdf", "插图pdf", "插图 pdf",
                "图文版pdf", "图文版 pdf", "带图报告", "图文报告", "配图报告", "带图片报告", "插图报告");
        // 自然语言中同时含有图片词和报告词也视为图文报告
        boolean mentionsImage = !explicitlyNoImage && containsAny(query,
                "图片", "照片", "配图", "找图", "搜图", "壁纸", "头像", "image", "photo", "图像", "picture");
        boolean mentionsPdf = containsAny(query, "生成pdf", "pdf", "报告", "文档", "生成报告", "生成文档");

        if (mentionsPdf) {
            return (explicitlyNeedImagePdf || mentionsImage) && !explicitlyNoImage
                    ? TaskType.PDF_REPORT_WITH_IMAGES
                    : TaskType.PDF_REPORT;
        }
        if (containsAny(query, "今天", "今日", "热点", "新闻", "最新")) {
            return TaskType.NEWS;
        }
        if (isPoiOrCampusLocationQuery(query)) {
            return TaskType.MAP;
        }
        if (containsAny(query, "核验图片", "验证图片", "verifyimages", "鉴真图片")) {
            return TaskType.IMAGE_VERIFY;
        }
        // 与 mentionsImage 对齐：含「照片/相片」等搜图意图须走 IMAGE_SEARCH，避免「搜索…照片」被误判为纯 SEARCH 而跳过配图
        if (!explicitlyNoImage && containsAny(query,
                "图片", "照片", "相片", "配图", "找图", "搜图", "壁纸", "头像", "图像", "图集",
                "image", "photo", "picture")) {
            return TaskType.IMAGE_SEARCH;
        }
        if (containsAny(query, "地图", "地址", "附近", "路线", "导航")) {
            return TaskType.MAP;
        }
        if (containsAny(query, "搜索", "查询", "查一下", "帮我查", "search")) {
            return TaskType.SEARCH;
        }
        return TaskType.CHAT;
    }

    private boolean needSearch(TaskType taskType) {
        return taskType == TaskType.SEARCH
                || taskType == TaskType.NEWS
                || taskType == TaskType.PDF_REPORT
                || taskType == TaskType.PDF_REPORT_WITH_IMAGES
                || taskType == TaskType.MAP
                || taskType == TaskType.MULTIMODAL_VERIFY
                || taskType == TaskType.IMAGE_SEARCH;
    }

    private boolean needImages(TaskType taskType, boolean pureText) {
        if (pureText) {
            return false;
        }
        return taskType == TaskType.IMAGE_SEARCH
                || taskType == TaskType.IMAGE_VERIFY
                || taskType == TaskType.PDF_REPORT_WITH_IMAGES
                || taskType == TaskType.MULTIMODAL_VERIFY;
    }

    private boolean needMcp(TaskType taskType) {
        return taskType == TaskType.MAP || taskType == TaskType.MULTIMODAL_VERIFY;
    }

    private List<String> buildSteps(TaskType taskType, TaskPlan plan) {
        List<String> steps = new ArrayList<>();
        steps.add("classify_task");
        switch (taskType) {
            case NEWS, SEARCH -> steps.add("research");
            case IMAGE_SEARCH, IMAGE_VERIFY -> steps.add("media");
            case PDF_REPORT -> steps.add("research");
            case PDF_REPORT_WITH_IMAGES -> {
                steps.add("research");
                if (plan.isNeedImages()) {
                    steps.add("media");
                }
            }
            case MAP -> {
                steps.add("research");
                if (plan.isNeedMcp()) {
                    steps.add("map_or_mcp");
                }
            }
            case MULTIMODAL_VERIFY -> {
                steps.add("media");
                steps.add("research");
            }
            case CHAT, UNKNOWN -> steps.add("direct_answer");
        }
        steps.add("compose_response");
        return steps;
    }

    private boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private String normalize(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).trim();
    }
}
