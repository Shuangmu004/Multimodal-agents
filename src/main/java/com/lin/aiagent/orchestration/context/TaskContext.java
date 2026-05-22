package com.lin.aiagent.orchestration.context;

import com.lin.aiagent.orchestration.model.TaskPlan;
import com.lin.aiagent.orchestration.model.TaskType;
import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Data
public class TaskContext {

    private String conversationId;
    private String userId;
    private String userQuery;
    private String imageUrl;
    private boolean pureText;
    private boolean enhancedImage;
    private boolean smartDecision;
    private TaskType taskType = TaskType.UNKNOWN;
    private TaskPlan taskPlan;
    private String researchSummary;
    private List<String> sourceUrls = new ArrayList<>();
    private List<String> imageUrls = new ArrayList<>();
    private List<String> verifiedImageUrls = new ArrayList<>();
    /** OSS URL → 图片具体描述（由视觉鉴真 facts 生成） */
    private Map<String, String> imageCaptions = new LinkedHashMap<>();
    private String markdownDraft;
    private String pdfFileName;
    private String finalAnswer;
    private boolean needSearch;
    private boolean needImages;
    private boolean needPdf;
    private boolean needMcp;
    private String orchestrationBrief;

    /** 入口 IntentRouter 给出的期望配图张数（可空）；优先于从用户原文正则解析 */
    private Integer intentRouterImageCountHint;
    /** 路由模型简短理由，便于日志与排障 */
    private String intentRouterReason;

    // ── SOP 流水线扩展字段 ──────────────────────────────────────────
    /** PlanningAgent 生成的子任务列表 */
    private List<String> subTasks = new ArrayList<>();
    /** PlanningAgent 生成的优化搜索关键词 */
    private List<String> searchQueries = new ArrayList<>();
    /** ReviewAgent 对当前输出的评分（1-5） */
    private int reviewScore = 5;
    /** ReviewAgent 指出的不足（用于重试时带入提示词） */
    private String reviewFeedback;
    /** 当前已重试次数 */
    private int retryCount = 0;
    /** 最大重试次数 */
    private static final int MAX_RETRY = 2;

    public boolean canRetry() {
        return retryCount < MAX_RETRY;
    }

    public void incrementRetry() {
        retryCount++;
    }

    public void putImageCaption(String url, String caption) {
        if (url != null && !url.isBlank() && caption != null && !caption.isBlank()) {
            imageCaptions.put(url, caption);
        }
    }

    public String getImageCaption(String url) {
        return imageCaptions.getOrDefault(url, "");
    }
}

