package com.lin.aiagent.orchestration.agent;

import com.lin.aiagent.orchestration.context.TaskContext;
import com.lin.aiagent.orchestration.model.TaskType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * SOP 流水线第一环：任务规划 Agent。
 * 对复杂任务（PDF/搜索/图片）生成结构化子任务和优化搜索词，写入 TaskContext，
 * 使下游执行器能更精准地检索和生成内容。
 */
@Component
@Slf4j
public class PlanningAgent {

    private static final String PLAN_SYSTEM = """
            你是一个任务规划专家。根据用户的查询和任务类型，输出结构化的执行计划。

            输出格式（严格遵守，每部分单独一行）：
            SUBTASKS:<用分号分隔的子任务列表，每个子任务是一句话的行动描述>
            QUERIES:<用分号分隔的2-3个优化搜索关键词，英文效果更好时用英文>

            要求：
            1. 子任务要具体、可执行，按执行顺序排列
            2. 搜索关键词要精准，避免过于宽泛
            3. 整个输出不超过3行，不要有其他说明文字
            4. 若用户要「关于某人物/战队/品牌/赛事等主题的带图 PDF 报告」，子任务与搜索词必须围绕该主体
               （生平、职业生涯、战队、荣誉、公开资料等），禁止加入「how to create a PDF with images」
               「Word 转 PDF 教程」等与主体无关的泛化排版词，除非用户明确要求排版教程。
            """;

    private final ChatClient chatClient;

    public PlanningAgent(ChatModel dashscopeChatModel) {
        this.chatClient = ChatClient.builder(dashscopeChatModel).build();
    }

    /**
     * 仅对复杂任务（PDF/搜索/新闻）运行规划，简单 CHAT 直接跳过。
     */
    public void plan(TaskContext context) {
        TaskType taskType = context.getTaskType();
        if (!shouldPlan(taskType)) {
            return;
        }
        try {
            String userPrompt = "用户查询：" + context.getUserQuery()
                    + "\n任务类型：" + taskType
                    + (StringUtils.hasText(context.getReviewFeedback())
                    ? "\n上轮审核反馈（第" + context.getRetryCount() + "次重试）：" + context.getReviewFeedback()
                    : "");

            String response = chatClient.prompt()
                    .system(PLAN_SYSTEM)
                    .user(userPrompt)
                    .call()
                    .content();

            if (!StringUtils.hasText(response)) return;

            for (String line : response.split("\n")) {
                line = line.trim();
                if (line.startsWith("SUBTASKS:")) {
                    List<String> tasks = Arrays.stream(line.substring(9).split(";"))
                            .map(String::trim)
                            .filter(StringUtils::hasText)
                            .collect(Collectors.toList());
                    context.setSubTasks(tasks);
                } else if (line.startsWith("QUERIES:")) {
                    List<String> queries = Arrays.stream(line.substring(8).split(";"))
                            .map(String::trim)
                            .filter(StringUtils::hasText)
                            .collect(Collectors.toList());
                    context.setSearchQueries(queries);
                    // 用第一个优化查询词覆盖 userQuery，提升搜索质量
                    if (!queries.isEmpty() && context.getRetryCount() == 0) {
                        context.setOrchestrationBrief("plan -> " + String.join(", ", queries));
                    }
                }
            }
            log.info("[PlanningAgent] taskType={} subTasks={} queries={}",
                    taskType, context.getSubTasks().size(), context.getSearchQueries());
        } catch (Exception e) {
            log.warn("[PlanningAgent] plan failed, skip: {}", e.getMessage());
        }
    }

    private boolean shouldPlan(TaskType taskType) {
        return taskType == TaskType.PDF_REPORT
                || taskType == TaskType.PDF_REPORT_WITH_IMAGES
                || taskType == TaskType.SEARCH
                || taskType == TaskType.NEWS
                || taskType == TaskType.IMAGE_SEARCH;
    }
}
