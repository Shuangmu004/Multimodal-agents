package com.lin.aiagent.orchestration.agent;

import com.lin.aiagent.orchestration.context.TaskContext;
import com.lin.aiagent.orchestration.model.TaskType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * SOP 流水线最后一环：质量审核 Agent。
 * 对 ResearchExecutor 等的产出评分，
 * 评分不足（< 3）且还有重试机会时，写入 reviewFeedback 让 Orchestrator 重跑。
 */
@Component
@Slf4j
public class ReviewAgent {

    private static final String REVIEW_SYSTEM = """
            你是一个内容质量审核员。根据用户原始问题和当前内容输出，评估质量。

            输出格式（严格遵守，只输出这一行）：
            SCORE:<1-5> ISSUE:<一句话指出最主要的不足，若无不足写"无">

            【意图区分——必须先读用户问题再打分】
            A) 若用户要的是「关于某人/某队/某产品/某事件…的（带图）PDF/报告」（主题内容型），
               合格标准：正文是否充分介绍该主题（背景、要点、时间线或成就等）、结构清晰、与主题强相关。
               不要求正文包含「如何用 Word/Python 导出 PDF」「操作步骤类教程」；不要求教人使用第三方「AI 文档生成器」。
            B) 仅当用户明确要「教程、怎么做、如何制作/导出 PDF、用什么工具、命令行/代码步骤」时，才按教程完整性评分。

            评分标准：
            5 - 内容准确、完整、结构清晰，充分回答用户问题
            4 - 基本满足要求，有小瑕疵
            3 - 部分满足，有明显缺失
            2 - 内容较少或偏题
            1 - 完全不符合要求或为空
            """;

    private final ChatClient chatClient;

    public ReviewAgent(ChatModel dashscopeChatModel) {
        this.chatClient = ChatClient.builder(dashscopeChatModel).build();
    }

    /**
     * 审核当前阶段产出，将评分和反馈写入 context。
     * 返回 true 表示质量达标（无需重试），false 表示需要重试。
     */
    public boolean review(TaskContext context) {
        TaskType taskType = context.getTaskType();
        if (!shouldReview(taskType)) {
            return true;
        }

        String content = resolveContent(context);
        if (!StringUtils.hasText(content)) {
            log.warn("[ReviewAgent] no content to review for taskType={}", taskType);
            context.setReviewScore(1);
            context.setReviewFeedback("检索结果为空，需要重新搜索");
            return false;
        }

        try {
            int cap = (taskType == TaskType.PDF_REPORT || taskType == TaskType.PDF_REPORT_WITH_IMAGES)
                    ? 4000
                    : 1500;
            String userPrompt = "用户问题：" + context.getUserQuery()
                    + "\n\n当前产出内容：\n" + content.substring(0, Math.min(content.length(), cap));

            String response = chatClient.prompt()
                    .system(REVIEW_SYSTEM)
                    .user(userPrompt)
                    .call()
                    .content();

            if (!StringUtils.hasText(response)) return true;

            int score = extractScore(response);
            String issue = extractIssue(response);
            context.setReviewScore(score);
            context.setReviewFeedback(issue);

            log.info("[ReviewAgent] taskType={} score={} issue={} retryCount={}",
                    taskType, score, issue, context.getRetryCount());

            // 分数 >= 3 视为达标，或已无重试机会
            if (score >= 3 || !context.canRetry()) {
                return true;
            }
            context.incrementRetry();
            return false;

        } catch (Exception e) {
            log.warn("[ReviewAgent] review failed, skip retry: {}", e.getMessage());
            return true;
        }
    }

    private boolean shouldReview(TaskType taskType) {
        return taskType == TaskType.SEARCH
                || taskType == TaskType.NEWS
                || taskType == TaskType.PDF_REPORT
                || taskType == TaskType.PDF_REPORT_WITH_IMAGES;
    }

    private String resolveContent(TaskContext context) {
        return context.getResearchSummary();
    }

    private int extractScore(String response) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("SCORE:(\\d)").matcher(response);
        if (m.find()) {
            try { return Integer.parseInt(m.group(1)); } catch (NumberFormatException ignored) {}
        }
        return 5;
    }

    private String extractIssue(String response) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("ISSUE:(.+)").matcher(response);
        if (m.find()) return m.group(1).trim();
        return "无";
    }
}
