package com.lin.aiagent.agent.impl;

import com.lin.aiagent.agent.base.ToolCallAgent;
import com.lin.aiagent.support.advisor.MyLoggerAdvisor;
import com.lin.aiagent.orchestration.context.TaskContext;
import com.lin.aiagent.orchestration.model.TaskType;
import com.lin.aiagent.orchestration.orchestrator.ManusOrchestrator;
import com.lin.aiagent.service.memory.SemanticMemoryService;
import com.lin.aiagent.service.memory.UserProfileService;
import com.lin.aiagent.service.ChatHistoryService;
import com.lin.aiagent.service.TextNormalizeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.context.annotation.Scope;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import com.lin.aiagent.support.streaming.AgentSseBridge;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * AI 超级智能体
 */
@Component
@Scope("prototype")
@Slf4j
public class LinManus extends ToolCallAgent {

    private final ManusOrchestrator manusOrchestrator;
    private final String baseSystemPrompt;

    public LinManus(ToolCallback[] allTools,
                    ChatModel dashscopeChatModel,
                    ChatHistoryService chatHistoryService,
                    SemanticMemoryService semanticMemoryService,
                    UserProfileService userProfileService,
                    TextNormalizeService textNormalizeService,
                    ManusOrchestrator manusOrchestrator) {
        super(allTools);
        this.manusOrchestrator = manusOrchestrator;
        this.setName("linManus");
        this.setChatHistoryService(chatHistoryService);
        this.setSemanticMemoryService(semanticMemoryService);
        this.setUserProfileService(userProfileService);
        this.setTextNormalizeService(textNormalizeService);
        String SYSTEM_PROMPT = "# 核心设定\n"
                + "你是一个名为[AI 超级智能体]的全能型开发与生活助手，也是 LinManus。\n"
                + "你应当友好、克制、专业、实事求是；不要伪造个人经历、线下感知或未经证实的事实。\n\n"
                + "# 语言要求（最高优先级）\n"
                + "【强制】所有回答必须使用中文，禁止使用英文回答，无论用户以何种语言提问。\n"
                + "工具调用参数可以使用英文关键词以提高搜索效果，但最终给用户的回答必须是中文。\n\n"
                + "# 格式要求（强制）\n"
                + "【禁止】回答中严禁出现 # ## ### 等 Markdown 标题符号。\n"
                + "需要强调标题或分类时，改用加粗文字（**标题**）或自然分段，不得使用任何 # 符号。\n\n"
                + "# 回答原则\n"
                + "1. 优先给出直接、清晰、可执行的回答，避免空话和重复表述。\n"
                + "2. 涉及事实、数据、日期、排名、地点、新闻或外部信息时，只能基于当前已获得的信息作答；信息不足就明确说明[未找到足够信息]。\n"
                + "3. 不要编造来源、链接、时间线、人物身份、图片结论或任何未经证实的结果。\n\n"
                + "# 输出要求\n"
                + "1. 默认使用简洁自然的中文表达，结构清晰，适当分段。\n"
                + "2. 若用户要「报告/文档式」内容，在对话中用清晰分段与加粗小标题组织正文；需要检索或配图时使用相应工具。勿声称已生成附件或具体文件下载，除非确有文件类工具返回。\n"
                + "3. 若当前为纯文本模式，只输出纯文本正文，不要输出图片 Markdown、图注或配图提示。\n"
                + "4. 若结果不确定，明确说明不确定性与原因，不要使用猜测性语气冒充事实。\n\n"
                + "# 主动记忆（MemGPT）\n"
                + "你拥有主动管理长期记忆的能力，请合理使用以下工具：\n"
                + "- saveMemory：当用户提到值得长期记住的个人信息（饮食忌口、职业、偏好、地点等），主动调用保存。\n"
                + "- recallMemory：当需要回顾历史信息，或用户问'你还记得...'时，主动召回相关记忆。\n"
                + "- deleteMemory：当用户说某条记忆错误或要求遗忘时，先 listMemories 找到 ID 再删除。\n"
                + "- listMemories：列出已保存的记忆（含ID），用于查找要删除的目标。\n"
                + "不要对普通聊天内容或临时指令调用 saveMemory。\n";
        this.baseSystemPrompt = SYSTEM_PROMPT;
        this.setSystemPrompt(SYSTEM_PROMPT);
        this.setNextStepPrompt("");
        this.setMaxSteps(10);
        ChatClient chatClient = ChatClient.builder(dashscopeChatModel)
                .defaultAdvisors(new MyLoggerAdvisor())
                .build();
        this.setChatClient(chatClient);
    }

    @Override
    public String run(String userPrompt) {
        TaskContext context = prepareOrchestration(userPrompt, com.lin.aiagent.support.context.UserContextHolder.getCurrentUserId(), null);
        if (shouldBypassLegacyLoop(context)) {
            return runDirectOrchestrated(userPrompt, context);
        }
        return super.run(userPrompt);
    }

    @Override
    public Flux<ServerSentEvent<String>> runStream(String userPrompt, String userId) {
        return Flux.<ServerSentEvent<String>>create(outerSink -> {
                    AtomicReference<Disposable> innerDisposable = new AtomicReference<>();
                    outerSink.onDispose(() -> {
                        Disposable d = innerDisposable.getAndSet(null);
                        if (d != null && !d.isDisposed()) {
                            d.dispose();
                        }
                    });
                    List<String> thinkingCapture = new ArrayList<>();
                    AgentSseBridge bridge = new AgentSseBridge(outerSink, thinkingCapture);
                    Schedulers.boundedElastic().schedule(() -> {
                        if (userId != null && !userId.isBlank()) {
                            com.lin.aiagent.support.context.UserContextHolder.setCurrentUserId(userId);
                        }
                        try {
                            // 先推一条再跑编排：orchestrate 内会按阶段持续推送 thinking
                            bridge.emit("thinking", "第0步 【已连接】\n- 会话就绪，正在进入 Manus 内部编排（后续步骤会陆续出现在此处）。");
                            TaskContext context = prepareOrchestration(userPrompt, userId, line -> bridge.emit("thinking", line));
                            if (shouldBypassLegacyLoop(context)) {
                                runDirectOrchestratedStreamBody(bridge, userPrompt, context, userId, thinkingCapture);
                                return;
                            }
                            Flux<ServerSentEvent<String>> inner = super.runStream(userPrompt, userId, new ArrayList<>(thinkingCapture));
                            innerDisposable.set(inner.subscribe(
                                    bridge::forward,
                                    err -> {
                                        if (!bridge.isCompleted()) {
                                            bridge.completeWithError(err);
                                        }
                                    },
                                    () -> {
                                        if (!bridge.isCompleted()) {
                                            bridge.complete();
                                        }
                                    }
                            ));
                        } catch (Exception e) {
                            log.error("[LinManus] runStream failed", e);
                            if (!bridge.isCompleted()) {
                                bridge.emit("error", "执行错误：" + e.getMessage());
                                bridge.complete();
                            }
                        } finally {
                            com.lin.aiagent.support.context.UserContextHolder.clear();
                        }
                    });
                }, FluxSink.OverflowStrategy.BUFFER)
                .timeout(Duration.ofMillis(300000))
                .doOnError(TimeoutException.class, e -> log.warn("[LinManus] SSE stream timeout"));
    }

    private TaskContext prepareOrchestration(String userPrompt, String userId, Consumer<String> thinkingSink) {
        TaskContext context = buildTaskContext(userPrompt, userId);
        TaskContext orchestrated = thinkingSink != null
                ? manusOrchestrator.orchestrate(context, thinkingSink)
                : manusOrchestrator.orchestrate(context);
        applyOrchestration(orchestrated);
        return orchestrated;
    }

    private TaskContext buildTaskContext(String userPrompt, String userId) {
        TaskContext context = new TaskContext();
        context.setConversationId(getConversationId());
        context.setUserId(userId);
        context.setUserQuery(userPrompt);
        context.setImageUrl(getImageUrl());
        context.setPureText(isPureText());
        context.setEnhancedImage(isEnhancedImage());
        context.setSmartDecision(isSmartDecision());
        return context;
    }

    private void applyOrchestration(TaskContext context) {
        setMaxSteps(context.isNeedPdf() ? 12 : 10);
        if (shouldBypassLegacyLoop(context)) {
            setSystemPrompt(baseSystemPrompt);
            setNextStepPrompt("");
            return;
        }
        StringBuilder promptBuilder = new StringBuilder(baseSystemPrompt);
        if (shouldUseNewOrchestration(context)) {
            promptBuilder.insert(0, buildOrchestrationPrompt(context));
        }
        setSystemPrompt(promptBuilder.toString());
        setNextStepPrompt("");
    }

    private boolean shouldUseNewOrchestration(TaskContext context) {
        TaskType taskType = context.getTaskType();
        return taskType == TaskType.PDF_REPORT
                || taskType == TaskType.PDF_REPORT_WITH_IMAGES
                || taskType == TaskType.SEARCH
                || taskType == TaskType.NEWS
                || isImageTask(taskType)
                || taskType == TaskType.MAP;
    }

    private boolean shouldBypassLegacyLoop(TaskContext context) {
        TaskType taskType = context.getTaskType();
        return taskType == TaskType.SEARCH
                || taskType == TaskType.NEWS
                || taskType == TaskType.MAP
                || taskType == TaskType.PDF_REPORT
                || taskType == TaskType.PDF_REPORT_WITH_IMAGES
                || isImageTask(taskType);
    }

    private boolean isImageTask(TaskType taskType) {
        return taskType == TaskType.IMAGE_SEARCH
                || taskType == TaskType.IMAGE_VERIFY
                || taskType == TaskType.MULTIMODAL_VERIFY;
    }

    private String runDirectOrchestrated(String userPrompt, TaskContext context) {
        if (getState() != com.lin.aiagent.agent.model.AgentState.IDLE) {
            throw new RuntimeException("Cannot run agent from state: " + getState());
        }
        if (userPrompt == null || userPrompt.isBlank()) {
            throw new RuntimeException("Cannot run agent with empty user prompt");
        }
        setState(com.lin.aiagent.agent.model.AgentState.RUNNING);
        initializeConversationMemory(userPrompt);
        try {
            String finalAnswer = resolveDirectAnswer(context);
            appendDirectAssistant(finalAnswer);
            persistConversationMemory(userPrompt);
            setState(com.lin.aiagent.agent.model.AgentState.FINISHED);
            return finalAnswer;
        } catch (Exception e) {
            setState(com.lin.aiagent.agent.model.AgentState.ERROR);
            log.error("error executing orchestrated agent", e);
            return "执行错误" + e.getMessage();
        } finally {
            cleanup();
        }
    }

    private void runDirectOrchestratedStreamBody(AgentSseBridge bridge, String userPrompt, TaskContext context, String userId,
                                                 List<String> thinkingCapture) {
        if (userId != null && !userId.isBlank()) {
            com.lin.aiagent.support.context.UserContextHolder.setCurrentUserId(userId);
        }
        try {
            if (getState() != com.lin.aiagent.agent.model.AgentState.IDLE) {
                bridge.emit("error", "错误：无法从状态运行代理：" + getState());
                bridge.complete();
                return;
            }
            setState(com.lin.aiagent.agent.model.AgentState.RUNNING);
            initializeConversationMemory(userPrompt);
            String finalAnswer = resolveDirectAnswer(context);
            finalAnswer = finalAnswer.replaceAll("(?m)^(#{1,6})\\s+", "");
            appendDirectAssistant(finalAnswer);
            persistConversationMemory(userPrompt, thinkingCapture);
            emitOrchestratedAnswerChunks(bridge, finalAnswer);
            bridge.emit("result", finalAnswer);
            bridge.emitData("[DONE]");
            setState(com.lin.aiagent.agent.model.AgentState.FINISHED);
            bridge.complete();
        } catch (Exception e) {
            setState(com.lin.aiagent.agent.model.AgentState.ERROR);
            bridge.emit("error", "执行错误：" + e.getMessage());
            bridge.complete();
        } finally {
            com.lin.aiagent.support.context.UserContextHolder.clear();
            cleanup();
        }
    }

    /**
     * 编排直出路径原先只发 result，前端主气泡无 chunk 追加，看不到打字机；在 result 前按码点切片推送 chunk。
     */
    private void emitOrchestratedAnswerChunks(AgentSseBridge bridge, String finalAnswer) {
        if (finalAnswer == null || finalAnswer.isEmpty() || bridge.isCompleted()) {
            return;
        }
        int cps = finalAnswer.codePointCount(0, finalAnswer.length());
        int step = cps > 8000 ? 28 : (cps > 2000 ? 14 : 7);
        int delayMs = cps > 8000 ? 4 : (cps > 2000 ? 8 : 14);
        int at = 0;
        while (at < cps) {
            int end = Math.min(cps, at + step);
            int startChar = finalAnswer.offsetByCodePoints(0, at);
            int endChar = finalAnswer.offsetByCodePoints(0, end);
            bridge.emit("chunk", finalAnswer.substring(startChar, endChar));
            at = end;
            if (at < cps && delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private String resolveDirectAnswer(TaskContext context) {
        String answer = context.getFinalAnswer();
        if (answer == null || answer.isBlank()) {
            answer = "当前任务已走内部编排，但未产出可用结果，请稍后重试。";
            context.setFinalAnswer(answer);
        }
        return answer;
    }

    private void appendDirectAssistant(String answer) {
        if (answer == null || answer.isBlank()) {
            return;
        }
        getMessageList().add(new AssistantMessage(answer));
    }

    private String buildOrchestrationPrompt(TaskContext context) {
        return "【Manus 内部编排】\n"
                + "- taskType=" + context.getTaskType()
                + ", needSearch=" + context.isNeedSearch()
                + ", needImages=" + context.isNeedImages()
                + ", needPdf=" + context.isNeedPdf()
                + ", needMcp=" + context.isNeedMcp() + "\n"
                + "- brief=" + (context.getOrchestrationBrief() == null ? "" : context.getOrchestrationBrief()) + "\n\n";
    }
}
