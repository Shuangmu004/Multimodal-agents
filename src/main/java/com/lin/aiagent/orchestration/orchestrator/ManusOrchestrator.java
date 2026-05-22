package com.lin.aiagent.orchestration.orchestrator;

import com.lin.aiagent.orchestration.agent.PlanningAgent;
import com.lin.aiagent.orchestration.agent.ReviewAgent;
import com.lin.aiagent.orchestration.composer.ResponseComposer;
import com.lin.aiagent.orchestration.context.TaskContext;
import com.lin.aiagent.orchestration.executor.MediaExecutor;
import com.lin.aiagent.orchestration.executor.ResearchExecutor;
import com.lin.aiagent.orchestration.model.TaskPlan;
import com.lin.aiagent.orchestration.model.TaskType;
import com.lin.aiagent.orchestration.planner.TaskPlanner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

@Component
@Slf4j
public class ManusOrchestrator {

    private final TaskPlanner taskPlanner;
    private final PlanningAgent planningAgent;
    private final ResearchExecutor researchExecutor;
    private final MediaExecutor mediaExecutor;
    private final ReviewAgent reviewAgent;
    private final ResponseComposer responseComposer;

    public ManusOrchestrator(TaskPlanner taskPlanner,
                             PlanningAgent planningAgent,
                             ResearchExecutor researchExecutor,
                             MediaExecutor mediaExecutor,
                             ReviewAgent reviewAgent,
                             ResponseComposer responseComposer) {
        this.taskPlanner = taskPlanner;
        this.planningAgent = planningAgent;
        this.researchExecutor = researchExecutor;
        this.mediaExecutor = mediaExecutor;
        this.reviewAgent = reviewAgent;
        this.responseComposer = responseComposer;
    }

    public TaskContext orchestrate(TaskContext context) {
        return orchestrate(context, null);
    }

    /**
     * @param onThinking 非空时在每个可见阶段向 SSE 推送一条结构化「思考过程」（便于长耗时编排时界面有反馈）
     */
    public TaskContext orchestrate(TaskContext context, Consumer<String> onThinking) {
        TaskPlan plan = taskPlanner.plan(context);
        context.setTaskPlan(plan);
        context.setTaskType(plan.getTaskType());
        context.setNeedSearch(plan.isNeedSearch());
        context.setNeedImages(plan.isNeedImages());
        context.setNeedPdf(plan.isNeedPdf());
        context.setNeedMcp(plan.isNeedMcp());
        context.setOrchestrationBrief(String.join(" -> ", plan.getSteps()));
        log.info("[Orchestrator] taskType={} needSearch={} needImages={} needPdf={} pureText={}",
                plan.getTaskType(), plan.isNeedSearch(), plan.isNeedImages(), plan.isNeedPdf(),
                context.isPureText());

        safeThink(onThinking, buildStep1Analyze(context, plan));

        planningAgent.plan(context);
        safeThink(onThinking, buildStep2Decompose(context));

        boolean approved = false;
        while (!approved) {
            if (context.getRetryCount() > 0) {
                log.info("[Orchestrator] retry #{}, feedback={}", context.getRetryCount(), context.getReviewFeedback());
                safeThink(onThinking, buildRetryBanner(context));
                planningAgent.plan(context);
                context.setResearchSummary(null);
                context.setMarkdownDraft(null);
            }

            String retrySuffix = context.getRetryCount() > 0 ? "（重试轮次）" : "";

            if (context.isNeedSearch()) {
                safeThink(onThinking, "第3步 【信息检索】" + retrySuffix + "\n- 正在从网页、新闻或内部知识源拉取可引用材料，可能需要数秒至数十秒。");
                runWithHeartbeat(onThinking, () -> researchExecutor.execute(context), "信息检索");
                safeThink(onThinking, buildStep3ResearchDone(context));
            } else {
                safeThink(onThinking, "第3步 【信息检索】\n- 本轮不需要单独检索步骤，已跳过。");
            }

            if (context.isNeedImages()) {
                safeThink(onThinking, "第4步 【图片与多模态】" + retrySuffix + "\n- 正在搜索配图、拉取候选图或做视觉核验，通常比纯文字更耗时。");
                runWithHeartbeat(onThinking, () -> mediaExecutor.execute(context), "图片与多模态");
                safeThink(onThinking, buildStep4MediaDone(context));
            } else {
                safeThink(onThinking, "第4步 【图片与多模态】\n- 未启用配图/核验，已跳过。");
            }

            safeThink(onThinking, "第5步 【长文交付】\n- 正在将检索与审核结果整理为对话中的结构化长文与引用。");
            safeThink(onThinking, buildStep5DocumentDone(context));

            if (needsQualityReview(context.getTaskType())) {
                safeThink(onThinking, "第6步 【质量审核】" + retrySuffix + "\n- 正在用独立审核模型检查相关性、完整性与明显风险。");
            } else {
                safeThink(onThinking, "第6步 【质量审核】\n- 当前任务类型不做自动打分审核，已跳过。");
            }

            if (needsQualityReview(context.getTaskType())) {
                approved = runWithHeartbeat(onThinking, () -> reviewAgent.review(context), "质量审核");
            } else {
                approved = reviewAgent.review(context);
            }
            if (needsQualityReview(context.getTaskType())) {
                safeThink(onThinking, buildStep6ReviewResult(context, approved));
            }

            if (!approved && needsQualityReview(context.getTaskType()) && context.canRetry()) {
                safeThink(onThinking, "- 审核未达标，将带着具体反馈进入下一轮改进。");
            }
        }

        safeThink(onThinking, "第7步 【生成可见回答】\n- 正在把检索摘要、图片元数据、审核结论等组装成最终中文答复。");
        String composed = runWithHeartbeat(onThinking, () -> responseComposer.compose(context), "生成可见回答");
        context.setFinalAnswer(composed);
        int approxChars = context.getFinalAnswer() != null ? context.getFinalAnswer().length() : 0;
        safeThink(onThinking, "第7步 【生成可见回答】（本段已完成）\n- 正文约 " + approxChars + " 字，接下来由界面流式展示。");

        return context;
    }

    private static void safeThink(Consumer<String> onThinking, String text) {
        if (onThinking != null && StringUtils.hasText(text)) {
            onThinking.accept(text);
        }
    }

    private static final long HEARTBEAT_INITIAL_SEC = 3;
    private static final long HEARTBEAT_PERIOD_SEC = 5;

    /**
     * 长耗时阶段定时推送「（进度）…已用时约 N 秒」，避免 SSE 长时间无字节；onThinking 为空时不启线程。
     */
    private static void runWithHeartbeat(Consumer<String> onThinking, Runnable work, String phaseShortLabel) {
        if (onThinking == null) {
            work.run();
            return;
        }
        runWithHeartbeat(onThinking, () -> {
            work.run();
            return true;
        }, phaseShortLabel);
    }

    private static <T> T runWithHeartbeat(Consumer<String> onThinking, Supplier<T> supplier, String phaseShortLabel) {
        if (onThinking == null) {
            return supplier.get();
        }
        AtomicBoolean done = new AtomicBoolean(false);
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "manus-orch-hb");
            t.setDaemon(true);
            return t;
        });
        long t0 = System.currentTimeMillis();
        ScheduledFuture<?> tick = scheduler.scheduleAtFixedRate(() -> {
            if (done.get()) {
                return;
            }
            long sec = TimeUnit.MILLISECONDS.toSeconds(System.currentTimeMillis() - t0);
            safeThink(onThinking, "（进度）" + phaseShortLabel + "仍在执行，已用时约 " + sec + " 秒。");
        }, HEARTBEAT_INITIAL_SEC, HEARTBEAT_PERIOD_SEC, TimeUnit.SECONDS);
        try {
            return supplier.get();
        } finally {
            done.set(true);
            tick.cancel(false);
            scheduler.shutdownNow();
        }
    }

    private static boolean needsQualityReview(TaskType taskType) {
        if (taskType == null) {
            return false;
        }
        return taskType == TaskType.SEARCH
                || taskType == TaskType.NEWS
                || taskType == TaskType.IMAGE_SEARCH
                || taskType == TaskType.PDF_REPORT
                || taskType == TaskType.PDF_REPORT_WITH_IMAGES;
    }

    private static String buildStep1Analyze(TaskContext context, TaskPlan plan) {
        String q = context.getUserQuery() == null ? "" : context.getUserQuery().trim();
        StringBuilder sb = new StringBuilder();
        sb.append("第1步 【解析请求】\n");
        sb.append("- 用户问题：").append(clamp(q, 220)).append('\n');
        sb.append("- 识别类型：").append(taskTypeLabel(plan.getTaskType())).append('\n');
        sb.append("- 能力开关：").append(buildCapabilityLine(plan)).append('\n');
        if (StringUtils.hasText(context.getIntentRouterReason())) {
            sb.append("- 意图路由：").append(clamp(context.getIntentRouterReason(), 160));
            if (context.getIntentRouterImageCountHint() != null) {
                sb.append("（模型建议配图约 ").append(context.getIntentRouterImageCountHint()).append(" 张）");
            }
            sb.append('\n');
        }
        sb.append("- 计划路径：").append(plan.getSteps() == null || plan.getSteps().isEmpty()
                ? "（Planner 未给出细分步骤）" : String.join(" → ", plan.getSteps()));
        return sb.toString();
    }

    private static String buildCapabilityLine(TaskPlan plan) {
        List<String> caps = new ArrayList<>();
        if (plan.isNeedSearch()) {
            caps.add("检索");
        }
        if (plan.isNeedImages()) {
            caps.add("配图/多模态");
        }
        if (plan.isNeedPdf()) {
            caps.add("长文交付");
        }
        if (plan.isNeedMcp()) {
            caps.add("MCP");
        }
        if (caps.isEmpty()) {
            return "以对话直出为主（未打开检索、配图或长文交付）";
        }
        return String.join("、", caps);
    }

    private static String buildStep2Decompose(TaskContext context) {
        List<String> sub = context.getSubTasks() == null ? List.of() : context.getSubTasks();
        List<String> queries = context.getSearchQueries() == null ? List.of() : context.getSearchQueries();
        if (sub.isEmpty() && queries.isEmpty()) {
            return "第2步 【任务分解】\n- 当前任务较简单或类型为闲聊，未生成额外子任务清单（将直接执行后续步骤）。";
        }
        StringBuilder sb = new StringBuilder("第2步 【任务分解】\n");
        if (!sub.isEmpty()) {
            sb.append("- 子任务：\n");
            for (String t : sub) {
                sb.append("  · ").append(clamp(t, 160)).append('\n');
            }
        }
        if (!queries.isEmpty()) {
            sb.append("- 优化检索词：\n");
            for (String q : queries) {
                sb.append("  · ").append(clamp(q, 120)).append('\n');
            }
        }
        return sb.toString().trim();
    }

    private static String buildRetryBanner(TaskContext context) {
        String fb = context.getReviewFeedback() == null ? "" : context.getReviewFeedback().trim();
        return "（编排重试）第 " + context.getRetryCount() + " 轮\n- 审核反馈摘要：" + clamp(fb, 200)
                + "\n- 将清空上轮草稿并重新规划、检索与生成。";
    }

    private static String buildStep3ResearchDone(TaskContext context) {
        String summary = context.getResearchSummary();
        int len = summary == null ? 0 : summary.length();
        int urls = context.getSourceUrls() == null ? 0 : context.getSourceUrls().size();
        return "第3步 【信息检索】（本段已完成）\n- 已整理要点约 " + len + " 字，检出链接约 " + urls + " 条（含去重前统计）。";
    }

    private static String buildStep4MediaDone(TaskContext context) {
        int verified = context.getVerifiedImageUrls() == null ? 0 : context.getVerifiedImageUrls().size();
        int raw = context.getImageUrls() == null ? 0 : context.getImageUrls().size();
        return "第4步 【图片与多模态】（本段已完成）\n- 候选图 " + raw + " 张，通过核验/绑定 " + verified + " 张。"
                + (verified == 0 ? " 若结果为 0，可能是搜索未返回可用图或核验未通过。" : "");
    }

    private static String buildStep5DocumentDone(TaskContext context) {
        boolean hasDraft = StringUtils.hasText(context.getMarkdownDraft());
        return "第5步 【长文交付】（本段已完成）\n- "
                + "最终回答以对话正文与引用形式呈现。"
                + (hasDraft ? " 已准备内部 Markdown 草稿供审核。" : "");
    }

    private static String buildStep6ReviewResult(TaskContext context, boolean approved) {
        int score = context.getReviewScore();
        String issue = context.getReviewFeedback() == null ? "" : context.getReviewFeedback().trim();
        if (approved) {
            return "第6步 【质量审核】（已通过）\n- 评分：" + score + "/5。"
                    + (StringUtils.hasText(issue) && !"无".equals(issue) ? " 备注：" + clamp(issue, 160) : "");
        }
        return "第6步 【质量审核】（未通过，将重试）\n- 评分：" + score + "/5，主要问题：" + clamp(issue, 200);
    }

    private static String taskTypeLabel(TaskType type) {
        if (type == null) {
            return "未知";
        }
        return switch (type) {
            case CHAT -> "闲聊/通用对话";
            case SEARCH -> "检索问答";
            case NEWS -> "资讯/新闻";
            case IMAGE_SEARCH -> "以图搜文/找图";
            case IMAGE_VERIFY -> "图片核验";
            case PDF_REPORT -> "专题长文";
            case PDF_REPORT_WITH_IMAGES -> "带图专题长文";
            case MAP -> "地图/地点";
            case MULTIMODAL_VERIFY -> "多模态核验";
            case UNKNOWN -> "未分类";
        };
    }

    private static String clamp(String s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.replace("\r", " ").replace("\n", " ").trim();
        if (t.length() <= max) {
            return t;
        }
        return t.substring(0, max) + "…";
    }
}
