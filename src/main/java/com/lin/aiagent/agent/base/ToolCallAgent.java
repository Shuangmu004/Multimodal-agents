package com.lin.aiagent.agent.base;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lin.aiagent.support.advisor.ReReadingAdvisor;
import com.lin.aiagent.agent.model.AgentState;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.ToolCallback;
import com.lin.aiagent.support.streaming.AgentSseBridge;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import jakarta.annotation.PostConstruct;

/**
 * 处理工具调用的基础代理类
 */
@EqualsAndHashCode(callSuper = true)
@Data
@Slf4j
public class ToolCallAgent extends ReActAgent {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Pattern HTTP_URL_PATTERN = Pattern.compile("https?://[^\\s,\\]\\)]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMAGE_META_JSON_PATTERN = Pattern.compile("(?:UploadedImageMeta|VerifiedImageMeta)\\(JSON\\):\\s*(\\[[\\s\\S]*])", Pattern.CASE_INSENSITIVE);
    private static final int MAX_SAME_SIGNATURE_CALL = 2;
    private static final int MAX_CONSECUTIVE_REPEAT = 3;
    private static final int MAX_SEARCH_IMAGES_CALL_PER_ROUND = 1;
    private static final long TOOL_EXECUTION_TIMEOUT_MS = 28000L;
    private static final long THINK_STREAM_TIMEOUT_MS = 45000L;
    private static final int REPORT_IMAGE_RISK_WARN_THRESHOLD = 24;

    /** 保留占位，便于日志与后续扩展；已不再与 PDF 流水线绑定 */
    private enum TaskStage { COLLECTING_CONTENT }

    private final ToolCallback[] availableTools;
    private ChatResponse toolCallChatResponse;
    private final ToolCallingManager toolCallingManager;
    private final ChatOptions chatOptions;
    private final Map<String, Integer> toolSignatureCount = new HashMap<>();
    private final Map<String, Integer> toolExecutionCount = new HashMap<>();
    private String lastToolSignature = "";
    private int consecutiveRepeatCount = 0;
    private int toolStepIndex = 0;
    private int enhancedImageCompensateAttempts = 0;

    @org.springframework.beans.factory.annotation.Value("${spring.ai.dashscope.chat.vision-model}")
    private String visionModel;

    /**
     * true：输出 reasoning_content，首字往往更晚；false：优先降低首字延迟（推荐交互场景）。
     */
    @org.springframework.beans.factory.annotation.Value("${spring.ai.dashscope.chat.enable-thinking:false}")
    private boolean dashscopeEnableThinking;

    public ToolCallAgent(ToolCallback[] availableTools) {
        super();
        this.availableTools = availableTools;
        this.toolCallingManager = ToolCallingManager.builder().build();
        DashScopeChatOptions opts = DashScopeChatOptions.builder()
                .withInternalToolExecutionEnabled(false)
                .build();
        opts.setEnableThinking(false);
        opts.setIncrementalOutput(true);
        this.chatOptions = opts;
    }

    @PostConstruct
    public void applyDashScopeChatFlags() {
        if (this.chatOptions instanceof DashScopeChatOptions d) {
            d.setEnableThinking(dashscopeEnableThinking);
        }
    }

    @Override
    public boolean think() {
        if (StrUtil.isNotBlank(getNextStepPrompt())) {
            getMessageList().add(new UserMessage(getNextStepPrompt()));
        }
        log.info("[ToolCallAgent][策略生效] conversationId={} pureText={} enhancedImage={} smartDecision={} mode={}",
                StrUtil.blankToDefault(getConversationId(), "-"), isPureText(), isEnhancedImage(), isSmartDecision(), getImageGenMode());

        if (!isPureText() && "auto".equalsIgnoreCase(getImageGenMode())) {
            boolean shouldImage = shouldSuggestImageForQuery(getLatestUserMessage());
            setEnhancedImage(shouldImage);
            log.info("[ImagePolicyDecision] conversationId={} mode=auto query='{}' suggestImage={}", StrUtil.blankToDefault(getConversationId(), "-"), StrUtil.maxLength(getLatestUserMessage(), 60), shouldImage);
        }

        // 动态模型路由：有图片时切换到视觉模型（由 yml 的 spring.ai.dashscope.chat.vision-model 指定）
        ChatOptions effectiveOptions = this.chatOptions;
        boolean isVisionMode = StrUtil.isNotBlank(getImageUrl());
        if (isVisionMode) {
            DashScopeChatOptions visionOptions = DashScopeChatOptions.builder()
                    .withModel(visionModel)
                    .withInternalToolExecutionEnabled(false)
                    .build();
            visionOptions.setMultiModel(true);
            visionOptions.setIncrementalOutput(true);
            visionOptions.setEnableThinking(dashscopeEnableThinking);
            effectiveOptions = visionOptions;
            log.info("[ToolCallAgent] 检测到 imageUrl，动态切换视觉模型 {}，multi_model=true, incremental_output=true", visionModel);
        }

        // 【检测用户是否明确要求报告/文档式交付或传统上走「长文报告」流水线的提问】
        // 规则：必须含正向关键词，且不含明确否定词（"不要生成"/"禁止生成"/"不生成"等）
        boolean pdfRequested = false;
        for (Message msg : getMessageList()) {
            if (msg instanceof UserMessage) {
                String userText = msg.getText();
                if (userText != null) {
                    String lower = userText.toLowerCase();
                    // 否定句检测：如"不要生成文档"、"禁止生成PDF"、"不生成"
                    boolean negated = lower.contains("不要生成") || lower.contains("不生成")
                            || lower.contains("禁止生成") || lower.contains("不要pdf")
                            || lower.contains("不要文档") || lower.contains("不要报告")
                            || (lower.contains("不要") && lower.contains("文档"))
                            || (lower.contains("不要") && lower.contains("报告"))
                            || (lower.contains("不要") && lower.contains("pdf"));
                    if (!negated) {
                        boolean hasPdfKeyword = lower.contains("生成pdf") || lower.contains("制作pdf")
                                || lower.contains("导出pdf") || lower.contains("输出pdf")
                                || lower.contains("生成报告") || lower.contains("生成文档")
                                || lower.contains("制作报告") || lower.contains("制作文档")
                                || lower.contains("导出报告") || lower.contains("写报告")
                                || lower.contains("写一份") && (lower.contains("报告") || lower.contains("文档"))
                                || lower.contains("输出报告") || lower.contains("生成简历")
                                || (lower.contains("pdf") && (lower.contains("生成") || lower.contains("导出") || lower.contains("制作") || lower.contains("输出")));
                        if (hasPdfKeyword) {
                            pdfRequested = true;
                        }
                    }
                }
                break; // 只看第一条用户消息
            }
        }

        java.util.List<ToolCallback> dynamicToolList = new java.util.ArrayList<>();
        boolean allowImageTools = shouldAllowImageToolsForCurrentQuery(pdfRequested, isVisionMode);
        for (ToolCallback tool : availableTools) {
            String tName = tool.getToolDefinition().name().toLowerCase();
            if ((tName.contains("searchimages") || tName.contains("verifyimages")) && !allowImageTools) {
                log.info("[动态路由] 当前查询无图片意图，隐藏图片相关工具: {}", tName);
                continue;
            }
            if (isPureText() && !pdfRequested && (tName.contains("searchimages") || tName.contains("verifyimages"))) {
                log.info("[动态路由] pureText=true 且非 PDF 场景，隐藏图片相关工具: {}", tName);
                continue;
            }
            if (!isSmartDecision() && !isConservativeAllowedTool(tName)) {
                log.info("[动态路由] smartDecision=false，保守模式隐藏工具: {}", tName);
                continue;
            }
            if (tName.contains("verifyimages")) {
                if (allowImageTools && (isVisionMode || isEnhancedImage() || pdfRequested || hasImageIntent(getLatestUserMessage()))) {
                    dynamicToolList.add(tool);
                } else {
                    log.info("[动态路由] 当前任务不需要视觉核验，隐藏 verifyImages");
                }
            } else {
                dynamicToolList.add(tool);
            }
        }
        ToolCallback[] currentTools = dynamicToolList.toArray(new ToolCallback[0]);

        // 替换系统提示词中的时间占位符
        String resolvedSystemPrompt = getSystemPrompt();
        if (resolvedSystemPrompt != null) {
            ZonedDateTime now = ZonedDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));
            String currentTime = now.format(java.time.format.DateTimeFormatter.ofPattern(
                    "yyyy年MM月dd日 HH:mm:ss EEEE", java.util.Locale.CHINESE));
            String todayDate = now.toLocalDate().toString();
            String timezone = "Asia/Shanghai";

            if (resolvedSystemPrompt.contains("{{current_time}}")) {
                resolvedSystemPrompt = resolvedSystemPrompt.replace("{{current_time}}", currentTime);
            }
            if (resolvedSystemPrompt.contains("{{today_date}}")) {
                resolvedSystemPrompt = resolvedSystemPrompt.replace("{{today_date}}", todayDate);
            }
            if (resolvedSystemPrompt.contains("{{current_timezone}}")) {
                resolvedSystemPrompt = resolvedSystemPrompt.replace("{{current_timezone}}", timezone);
            }
        }

        // 视觉模式：在 System Prompt 头部注入图像识别增强指令
        if (isVisionMode) {
            String visionEnhancement = "你正在处理用户上传图片（imageUrl 非空），最高优先级规则：禁止直接基于视觉理解给最终结论，必须先调用 verifyImages 完成核验；并按问题类型继续做 searchNews/searchWeb/searchLlmContext/searchPlaces 或 MCP 交叉验证；证据不足时必须明确‘证据不足/无法确认’。\n"
                    + "请按以下步骤进行分析：\n"
                    + "1. 【图片内容描述】：详细描述图片中的视觉元素（人物、场景、物体、颜色、文字等）。\n"
                    + "2. 【身份/角色识别】：\n"
                    + "   - 如果是真实人物：识别姓名、职业、知名度等信息。\n"
                    + "   - 如果是游戏角色（如英雄联盟、王者荣耀、原神等）：识别角色名称（包括中文名和英文名）、所属游戏、技能特征。\n"
                    + "   - 如果是动漫/虚拟角色：识别角色名称、所属作品、外观特征。\n"
                    + "   - 如果无法确定：描述外观特征并给出最可能的推测，说明推测依据。\n"
                    + "3. 【补充信息】：基于识别结果，提供该人物/角色的相关背景知识。\n"
                    + "如果图片中包含文字，请原文转录并翻译（如为外文）。\n"
                    + "严禁使用‘大胆推测’、‘大概是’、‘应该是’等语气；若未完成核验请明确说明‘证据不足/无法确认’。\n\n";
            resolvedSystemPrompt = visionEnhancement + (resolvedSystemPrompt != null ? resolvedSystemPrompt : "");
        }

        // 【核心绝招：尾部伪造指令注入（Fake User Nudge）】
        // 在巨大的检索结果之后，直接在消息列表尾部追加一条强力 UserMessage，
        // 利用近因效应将注意力强行拉回生成任务，不污染全局 messageList
        java.util.List<Message> promptMessages = new java.util.ArrayList<>(getMessageList());
        try {
            // 判断是否有流式 emitter
            AgentSseBridge emitter = getStreamBridge();

            if (emitter != null) {
                // 流式调用：使用 chatResponse() 流，同时获取文本 chunk 和工具调用信息
                StringBuilder fullText = new StringBuilder();
                final List<AssistantMessage.ToolCall> collectedToolCalls = new java.util.ArrayList<>();
                // 记录已推送过工具名提示的工具，避免重复推送
                final java.util.Set<String> seenToolNames = new java.util.HashSet<>();

                try {
                    final java.util.List<Message> promptMessagesSnapshot = promptMessages;
                    final ChatOptions streamOptions = effectiveOptions;
                    final String streamSystemPrompt = resolvedSystemPrompt;
                    final ToolCallback[] streamTools = currentTools;
                    final AgentSseBridge streamEmitter = emitter;

                    // 流式转发：每个 token 到达时立即推送给 SSE，不先收集
                    CompletableFuture<Void> streamFuture = CompletableFuture.runAsync(() -> {
                        Iterable<org.springframework.ai.chat.model.ChatResponse> iterable =
                                getChatClient().prompt(new Prompt(promptMessagesSnapshot, streamOptions))
                                        .system(streamSystemPrompt)
                                        .advisors(new ReReadingAdvisor())
                                        .toolCallbacks(streamTools)
                                        .stream()
                                        .chatResponse()
                                        .toIterable();
                        for (org.springframework.ai.chat.model.ChatResponse response : iterable) {
                            if (response.getResult() == null || response.getResult().getOutput() == null) continue;
                            AssistantMessage output = response.getResult().getOutput();

                            // 0. 推理内容 (reasoning_content) 即时推送
                            try {
                                Object reasoningObj = response.getResult().getMetadata().get("reasoning_content");
                                if (reasoningObj != null) {
                                    String reasoning = reasoningObj.toString();
                                    if (!reasoning.isEmpty()) {
                                        String safeReasoning = getTextNormalizeService() != null
                                                ? getTextNormalizeService().normalizeForStreaming(reasoning)
                                                : reasoning;
                                        streamEmitter.emit("thinking", safeReasoning);
                                    }
                                }
                            } catch (Exception ignored) {}

                            // 1. 文本碎片：直接以 chunk 推送（打字机效果），工具调用时再发 clear_chunks 清除
                            String chunk = output.getText();
                            if (chunk != null && !chunk.isEmpty()) {
                                fullText.append(chunk);
                                String safeChunk = getTextNormalizeService() != null
                                        ? getTextNormalizeService().normalizeForStreaming(chunk)
                                        : chunk;
                                try {
                                    streamEmitter.emit("chunk", safeChunk);
                                } catch (Exception ex) {
                                    log.warn("[ToolCallAgent] SSE chunk send failed: {}", ex.getMessage());
                                }
                            }

                            // 2. 工具调用：仍在末尾收集，不提前推送
                            if (output.getToolCalls() != null && !output.getToolCalls().isEmpty()) {
                                for (AssistantMessage.ToolCall tc : output.getToolCalls()) {
                                    String tcKey = (tc.id() != null ? tc.id() : "unknown_id") + "|" + tc.name();
                                    seenToolNames.add(tcKey);
                                }
                                collectedToolCalls.clear();
                                collectedToolCalls.addAll(output.getToolCalls());
                            }
                        }
                    });
                    streamFuture.get(THINK_STREAM_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                } catch (TimeoutException streamTimeoutEx) {
                    log.warn("[ToolCallAgent] think stream timed out after {} ms", THINK_STREAM_TIMEOUT_MS, streamTimeoutEx);
                    getMessageList().add(new AssistantMessage("本轮工具规划超时，已停止继续调用工具。请缩小范围后重试。"));
                    setState(AgentState.FINISHED);
                    return false;
                } catch (Exception streamEx) {
                    log.warn("[ToolCallAgent] stream failed, fallback to sync: {}", streamEx.getMessage());
                    // 降级为同步调用
                    ChatResponse chatResponse = getChatClient().prompt(new Prompt(promptMessages, effectiveOptions))
                            .system(resolvedSystemPrompt)
                            .advisors(new ReReadingAdvisor())
                            .toolCallbacks(currentTools)
                            .call().chatResponse();
                    this.toolCallChatResponse = chatResponse;
                    AssistantMessage assistantMessage = chatResponse.getResult().getOutput();
                    List<AssistantMessage.ToolCall> toolCallList = assistantMessage.getToolCalls();
                    log.info(getName() + "的思考（降级同步）：" + assistantMessage.getText());
                    // 只有在没有工具调用时才手动追加，避免与 ToolCallingManager 重复追加
                    if (toolCallList == null || toolCallList.isEmpty() || !chatResponse.hasToolCalls()) {
                        getMessageList().add(assistantMessage);
                    }
                    return toolCallList != null && !toolCallList.isEmpty() && chatResponse.hasToolCalls();
                }

                // 有工具调用：构造带 toolCalls 的 AssistantMessage，走同步工具执行路径
                if (!collectedToolCalls.isEmpty()) {
                    List<AssistantMessage.ToolCall> dedupedToolCalls = deduplicateSearchImageCalls(collectedToolCalls);
                    // 有工具调用时，清除已推送的 chunk（避免计划描述污染主气泡）
                    try {
                        emitter.emit("clear_chunks", "");
                    } catch (Exception ignored) {}
                    // 如果既有文本又有工具调用，说明模型输出了"计划描述" + 工具指令
                    // 清空文本，防止口头计划污染思考框或最终答案
                    if (fullText.length() > 0) {
                        log.info("[ToolCallAgent] 检测到工具调用同时伴有文本描述（{}字），已清空防止污染",
                                fullText.length());
                        fullText.setLength(0);
                    }
                    // 【JSON 清洗】对 ToolCall arguments 中的非法换行符进行转义，防止 JSON 解析异常
                    List<AssistantMessage.ToolCall> cleanedToolCalls = dedupedToolCalls.stream()
                            .map(tc -> {
                                String args = tc.arguments();
                                if (args != null) {
                                    args = args.replace("\n", "\\n")
                                               .replace("\r", "\\r")
                                               .replace("\t", "\\t");
                                }
                                return new AssistantMessage.ToolCall(tc.id(), tc.type(), tc.name(), args);
                            })
                            .collect(Collectors.toList());

                    log.info(getName() + "选择了 " + cleanedToolCalls.size() + " 个工具（流式检测）："
                            + cleanedToolCalls.stream().map(tc -> tc.name() + "(" + tc.arguments() + ")")
                            .collect(Collectors.joining(", ")));
                    // 直接用流式收集到的 toolCalls 构造 AssistantMessage 加入消息列表
                    // 无需二次同步调用，避免模型第二次可能不再返回工具调用的问题
                    AssistantMessage toolCallMsg = new AssistantMessage("", java.util.Map.of(), cleanedToolCalls);
                    // 不手动追加：ToolCallingManager.executeToolCalls 会自动将其加入上下文，避免重复
                    this.toolCallChatResponse = new org.springframework.ai.chat.model.ChatResponse(
                            java.util.List.of(new org.springframework.ai.chat.model.Generation(toolCallMsg)));
                    return true;
                }

                // 无工具调用：强制出图模式下，若已有上传图但尚未鉴真，强制进入 verifyImages
                String verifiedUrls = collectVerifiedPassImageUrlsTextFromHistory();
                String uploadedUrls = collectImageUrlsFromHistory();
                if (isMustHaveImage() && StrUtil.isNotBlank(uploadedUrls) && StrUtil.isBlank(verifiedUrls)) {
                    String args = "{\"imageUrls\":\"" + uploadedUrls.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                            + "\",\"topicKeyword\":\"" + getLatestUserMessage().replace("\"", "") + "\",\"alreadyUsedUrls\":\"\"}";
                    AssistantMessage.ToolCall forceVerify = new AssistantMessage.ToolCall("img-verify-think-" + System.currentTimeMillis(), "function", "verifyImages", args);
                    this.toolCallChatResponse = new ChatResponse(List.of(new Generation(new AssistantMessage("", Map.of(), List.of(forceVerify)))));
                    log.info("[ToolOrchestrator] think阶段强制鉴真触发 imageCount={}", uploadedUrls.split("\\n").length);
                    return true;
                }

                // 无工具调用：强制出图模式下改为补搜，不直接结束
                if (isMustHaveImage() && StrUtil.isBlank(uploadedUrls) && enhancedImageCompensateAttempts < 2) {
                    enhancedImageCompensateAttempts++;
                    String query = StrUtil.maxLength(getLatestUserMessage(), 40) + " 高清图片";
                    String args = "{\"query\":\"" + query.replace("\"", "") + "\"}";
                    AssistantMessage.ToolCall forceCall = new AssistantMessage.ToolCall("img-think-" + enhancedImageCompensateAttempts, "function", "searchImages", args);
                    this.toolCallChatResponse = new ChatResponse(List.of(new Generation(new AssistantMessage("", Map.of(), List.of(forceCall)))));
                    log.info("[ToolOrchestrator] think阶段强制补搜触发 attempt={} query={}", enhancedImageCompensateAttempts, query);
                    return true;
                }

                // 无工具调用：直接回答，chunk 已实时推送完毕
                String collectedText = fullText.toString();
                log.info(getName() + "的思考（流式）：" + StrUtil.maxLength(collectedText, 100));

                // Reflexion：本轮有工具调用历史（说明这是工具执行后的最终回答），且回答有实质内容
                String toolFacts = getMessageList().stream()
                        .filter(m -> m instanceof ToolResponseMessage)
                        .map(m -> ((ToolResponseMessage) m).getResponses().stream()
                                .map(r -> "[" + r.name() + "] " + r.responseData())
                                .collect(java.util.stream.Collectors.joining("\n")))
                        .collect(java.util.stream.Collectors.joining("\n"));
                String finalText = collectedText;
                if (!toolFacts.isBlank() && collectedText.length() > 30) {
                    finalText = reflexion(collectedText, getLatestUserMessage(), toolFacts, emitter);
                }

                getMessageList().add(new AssistantMessage(finalText));
                return false;

            } else {
                // 无 emitter：原有同步调用逻辑
                ChatResponse chatResponse = getChatClient().prompt(new Prompt(promptMessages, effectiveOptions))
                        .system(resolvedSystemPrompt)
                        .advisors(new ReReadingAdvisor())
                        .toolCallbacks(currentTools)
                        .call()
                        .chatResponse();

                this.toolCallChatResponse = chatResponse;

                AssistantMessage assistantMessage = chatResponse.getResult().getOutput();
                List<AssistantMessage.ToolCall> toolCallList = assistantMessage.getToolCalls();
                if (toolCallList != null && !toolCallList.isEmpty()) {
                    toolCallList = toolCallList.stream()
                            .map(tc -> new AssistantMessage.ToolCall(
                                    tc.id(),
                                    tc.type(),
                                    tc.name(),
                                    tc.arguments()
                            ))
                            .collect(Collectors.toList());
                    assistantMessage = new AssistantMessage(assistantMessage.getText(), assistantMessage.getMetadata(), toolCallList);
                    this.toolCallChatResponse = new ChatResponse(List.of(new Generation(assistantMessage)));
                }

                String thinkText = assistantMessage.getText();
                log.info(getName() + "的思考：" + thinkText);

                // 退出条件 1：模型返回 STOP
                Generation generation = chatResponse.getResult();
                if (generation != null && generation.getMetadata() != null) {
                    String finishReason = String.valueOf(generation.getMetadata().getFinishReason());
                    if ("STOP".equalsIgnoreCase(finishReason) && toolCallList.isEmpty()) {
                        log.info(getName() + "：模型返回 STOP，已有充分回答，跳出循环");
                        getMessageList().add(assistantMessage);
                        return false;
                    }
                }

                // 退出条件 2：无工具调用请求
                if (toolCallList.isEmpty()) {
                    String verifiedUrls = collectVerifiedPassImageUrlsTextFromHistory();
                    String uploadedUrls = collectImageUrlsFromHistory();
                    if (isMustHaveImage() && StrUtil.isNotBlank(uploadedUrls) && StrUtil.isBlank(verifiedUrls)) {
                        String args = "{\"imageUrls\":\"" + uploadedUrls.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                                + "\",\"topicKeyword\":\"" + getLatestUserMessage().replace("\"", "") + "\",\"alreadyUsedUrls\":\"\"}";
                        AssistantMessage.ToolCall forceVerify = new AssistantMessage.ToolCall("img-verify-sync-" + System.currentTimeMillis(), "function", "verifyImages", args);
                        this.toolCallChatResponse = new ChatResponse(List.of(new Generation(new AssistantMessage("", Map.of(), List.of(forceVerify)))));
                        log.info("[ToolOrchestrator] 同步阶段强制鉴真触发 imageCount={}", uploadedUrls.split("\\n").length);
                        return true;
                    }
                    if (isMustHaveImage() && StrUtil.isBlank(uploadedUrls) && enhancedImageCompensateAttempts < 2) {
                        enhancedImageCompensateAttempts++;
                        String query = StrUtil.maxLength(getLatestUserMessage(), 40) + " 高清图片";
                        String args = "{\"query\":\"" + query.replace("\"", "") + "\"}";
                        AssistantMessage.ToolCall forceCall = new AssistantMessage.ToolCall("img-sync-" + enhancedImageCompensateAttempts, "function", "searchImages", args);
                        this.toolCallChatResponse = new ChatResponse(List.of(new Generation(new AssistantMessage("", Map.of(), List.of(forceCall)))));
                        log.info("[ToolOrchestrator] 同步阶段强制补搜触发 attempt={} query={}", enhancedImageCompensateAttempts, query);
                        return true;
                    }
                    log.info(getName() + "选择了 0 个工具，直接返回结果");
                    getMessageList().add(assistantMessage);
                    return false;
                }

                // 退出条件 3：hasToolCalls() 是 false
                if (!chatResponse.hasToolCalls()) {
                    log.info(getName() + "： hasToolCalls=false，无需调用工具");
                    getMessageList().add(assistantMessage);
                    return false;
                }

                log.info(getName() + "选择了 " + toolCallList.size() + " 个工具："
                        + toolCallList.stream()
                        .map(tc -> tc.name() + "(" + tc.arguments() + ")")
                        .collect(Collectors.joining(", ")));
                return true;
            }

        } catch (Exception e) {
            log.error(getName() + "的思考过程遇到了问题：" + e.getMessage());
            getMessageList().add(new AssistantMessage("处理时遇到了错误：" + e.getMessage()));
            return false;
        }
    }

    private List<AssistantMessage.ToolCall> deduplicateSearchImageCalls(List<AssistantMessage.ToolCall> toolCalls) {
        if (toolCalls == null || toolCalls.isEmpty()) {
            return toolCalls;
        }
        List<AssistantMessage.ToolCall> deduped = new ArrayList<>();
        Set<String> seenSearchQueries = new LinkedHashSet<>();
        for (AssistantMessage.ToolCall tc : toolCalls) {
            String toolName = tc == null || tc.name() == null ? "" : tc.name().toLowerCase();
            if (toolName.contains("searchimages")) {
                String normalizedQuery = normalizeSearchQuery(readJsonText(tc.arguments(), "query"));
                if (!seenSearchQueries.add(normalizedQuery)) {
                    log.info("[ToolOrchestrator] drop duplicated searchImages call in same think round, query={}", normalizedQuery);
                    continue;
                }
            }
            deduped.add(tc);
        }
        return deduped;
    }

    private String collectImageUrlsFromHistory() {
        Set<String> urls = new LinkedHashSet<>();
        for (Message msg : getMessageList()) {
            if (msg instanceof ToolResponseMessage toolMsg) {
                toolMsg.getResponses().forEach(response -> {
                    String name = response.name();
                    if (name != null && ("searchImages".equalsIgnoreCase(name)
                            || "searchImage".equalsIgnoreCase(name)
                            || "imageSearch".equalsIgnoreCase(name))) {
                        String responseData = response.responseData();
                        extractHttpUrls(responseData).forEach(urls::add);
                        extractMetaImageUrls(responseData).forEach(urls::add);
                    }
                });
            }
        }
        return String.join("\n", urls);
    }

    private String collectVerifiedPassImageUrlsTextFromHistory() {
        Set<String> urls = new LinkedHashSet<>();
        for (Message msg : getMessageList()) {
            if (msg instanceof ToolResponseMessage toolMsg) {
                toolMsg.getResponses().forEach(response -> {
                    String name = response.name();
                    if (name != null && name.equalsIgnoreCase("verifyImages")) {
                        String responseData = response.responseData();
                        extractVerifiedPassUrls(responseData).forEach(urls::add);
                    }
                });
            }
        }
        return String.join("\n", urls);
    }

    private int countCollectedImageUrls() {
        String urls = collectImageUrlsFromHistory();
        return StrUtil.isBlank(urls) ? 0 : urls.split("\\n").length;
    }

    private int countRawImageCandidatesFromHistory() {
        int raw = 0;
        for (Message msg : getMessageList()) {
            if (msg instanceof ToolResponseMessage toolMsg) {
                for (ToolResponseMessage.ToolResponse response : toolMsg.getResponses()) {
                    String name = response.name();
                    if (name != null && ("searchImages".equalsIgnoreCase(name)
                            || "searchImage".equalsIgnoreCase(name)
                            || "imageSearch".equalsIgnoreCase(name))) {
                        String text = response.responseData();
                        if (StrUtil.isBlank(text)) continue;
                        Matcher matcher = HTTP_URL_PATTERN.matcher(text);
                        while (matcher.find()) {
                            raw++;
                        }
                    }
                }
            }
        }
        return raw;
    }

    private List<String> extractHttpUrls(String text) {
        List<String> urls = new ArrayList<>();
        if (StrUtil.isBlank(text)) {
            return urls;
        }
        Matcher matcher = HTTP_URL_PATTERN.matcher(text);
        while (matcher.find()) {
            String url = matcher.group().trim();
            if (url.isEmpty()) continue;
            // 过滤非图片资源和噪图
            String lower = url.toLowerCase().split("\\?")[0];
            boolean looksLikeImage = lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                    || lower.endsWith(".png") || lower.endsWith(".gif") || lower.endsWith(".webp")
                    || lower.contains(".jpg") || lower.contains(".png") || lower.contains(".webp");
            if (!looksLikeImage) continue;
            // 过滤尺寸极小的图（URL 里含 size 参数暗示极小尺寸）
            if (lower.matches(".*[?&]s=(8|16|24|32|48)(&.*)?$")) continue;
            // 过滤明显的 logo/favicon/ad 等噪图
            boolean noisy = lower.contains("logo") || lower.contains("favicon")
                    || lower.contains("avatar") || lower.contains("icon")
                    || lower.contains("badge") || lower.contains("sprite")
                    || lower.contains("pixel") || lower.contains("tracking")
                    || lower.contains("1x1") || lower.contains("placeholder");
            if (noisy) continue;
            urls.add(url);
        }
        return urls;
    }

    private List<String> extractVerifiedPassUrls(String text) {
        if (StrUtil.isBlank(text)) {
            return List.of();
        }
        LinkedHashSet<String> urls = new LinkedHashSet<>();
        for (String line : text.split("\\r?\\n")) {
            String t = line == null ? "" : line.trim();
            if (t.isEmpty()) continue;
            try {
                JsonNode node = OBJECT_MAPPER.readTree(t);
                boolean pass = node.path("pass").asBoolean(false);
                String url = node.path("url").asText("").trim();
                if (pass && !url.isEmpty()) {
                    urls.add(url);
                }
            } catch (Exception ignored) {
            }
        }
        if (!urls.isEmpty()) {
            return new ArrayList<>(urls);
        }
        Matcher matcher = Pattern.compile("\\{[^\\n]*?\\\"url\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"[^\\n]*?\\\"pass\\\"\\s*:\\s*true[^\\n]*?}", Pattern.CASE_INSENSITIVE).matcher(text);
        while (matcher.find()) {
            String url = matcher.group(1);
            if (StrUtil.isNotBlank(url)) {
                urls.add(url.trim());
            }
        }
        return new ArrayList<>(urls);
    }

    private List<String> extractMetaImageUrls(String text) {
        if (StrUtil.isBlank(text)) {
            return List.of();
        }
        Matcher matcher = IMAGE_META_JSON_PATTERN.matcher(text);
        if (!matcher.find()) {
            return List.of();
        }
        String json = matcher.group(1);
        List<String> urls = new ArrayList<>();
        try {
            JsonNode arr = OBJECT_MAPPER.readTree(json);
            if (arr.isArray()) {
                for (JsonNode node : arr) {
                    String url = node.path("url").asText("").trim();
                    if (!url.isEmpty()) {
                        urls.add(url);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("[ToolCallAgent] parse image meta failed: {}", e.getMessage());
        }
        return urls;
    }

    @Override
    public String act() {
        if (toolCallChatResponse == null || !toolCallChatResponse.hasToolCalls()) {
            return "没有工具需要调用";
        }

        AssistantMessage output = toolCallChatResponse.getResult() != null ? toolCallChatResponse.getResult().getOutput() : null;
        List<AssistantMessage.ToolCall> requestedCalls = output == null || output.getToolCalls() == null
                ? new ArrayList<>()
                : new ArrayList<>(output.getToolCalls());

        List<AssistantMessage.ToolCall> allowedCalls = new ArrayList<>();
        List<String> blockedReasons = new ArrayList<>();
        int currentBatchSearchImagesCount = 0;
        boolean blockedByPureTextImageOnly = true;
        if (isEnhancedImage() && !isPureText()) {
            boolean hasSearchImage = requestedCalls.stream().anyMatch(tc -> tc.name() != null && tc.name().toLowerCase().contains("searchimages"));
            boolean hasVerifyImages = requestedCalls.stream().anyMatch(tc -> tc.name() != null && tc.name().toLowerCase().contains("verifyimages"));
            String verifiedUrls = collectVerifiedPassImageUrlsTextFromHistory();
            String uploadedUrls = collectImageUrlsFromHistory();
            if (StrUtil.isNotBlank(uploadedUrls) && StrUtil.isBlank(verifiedUrls) && !hasVerifyImages) {
                String args = "{\"imageUrls\":\"" + uploadedUrls.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                        + "\",\"topicKeyword\":\"" + getLatestUserMessage().replace("\"", "") + "\",\"alreadyUsedUrls\":\"\"}";
                requestedCalls = new ArrayList<>(List.of(new AssistantMessage.ToolCall("img-verify-" + System.currentTimeMillis(), "function", "verifyImages", args)));
                log.info("[ToolOrchestrator] enhancedImage 强制进入 verifyImages 阶段, imageCount={}", uploadedUrls.split("\\n").length);
            } else if (uploadedUrls.isBlank() && !hasSearchImage && enhancedImageCompensateAttempts < 2) {
                enhancedImageCompensateAttempts++;
                String query = StrUtil.maxLength(getLatestUserMessage(), 40) + " 高清图片";
                String args = "{\"query\":\"" + query.replace("\"", "") + "\"}";
                requestedCalls = new ArrayList<>(List.of(new AssistantMessage.ToolCall("img-comp-" + enhancedImageCompensateAttempts, "function", "searchImages", args)));
                log.info("[ToolOrchestrator] enhancedImage补搜触发 attempt={} query={}", enhancedImageCompensateAttempts, query);
            }
        }
        for (AssistantMessage.ToolCall tc : requestedCalls) {
            GuardDecision decision = evaluateToolCallGuard(tc.name(), tc.arguments());
            toolStepIndex++;
            log.info("[ToolOrchestrator] taskId={} stepIndex={} stage={} toolName={} normalizedArgsHash={} callCountForSameSignature={} decision={} reason={}",
                    StrUtil.blankToDefault(getConversationId(), "-"), toolStepIndex, determineStage(), tc.name(),
                    decision.signature(), decision.callCount(), decision.decision(), decision.reason());
            if ("ALLOW".equals(decision.decision())) {
                String toolNameLower = tc.name() == null ? "" : tc.name().toLowerCase();
                if (toolNameLower.contains("searchimages")) {
                    currentBatchSearchImagesCount++;
                    if (currentBatchSearchImagesCount > MAX_SEARCH_IMAGES_CALL_PER_ROUND) {
                        blockedReasons.add("SEARCH_IMAGES_BATCH_LIMIT");
                        blockedByPureTextImageOnly = false;
                        continue;
                    }
                }
                String finalArgs = decision.patchedArguments() == null ? tc.arguments() : decision.patchedArguments();
                allowedCalls.add(new AssistantMessage.ToolCall(tc.id(), tc.type(), tc.name(), finalArgs));
            } else if ("STOP".equals(decision.decision()) || "CIRCUIT_BREAK".equals(decision.decision())) {
                setState(AgentState.FINISHED);
            } else {
                blockedReasons.add(decision.reason());
                String tName = tc.name() == null ? "" : tc.name().toLowerCase();
                if (!("PURE_TEXT_MODE".equals(decision.reason())
                        && (tName.contains("searchimages") || tName.contains("verifyimages")))) {
                    blockedByPureTextImageOnly = false;
                }
            }
        }

        log.info("[ToolPolicy] conversationId={} pureText={} enhancedImage={} smartDecision={} blockedReasons={}",
                StrUtil.blankToDefault(getConversationId(), "-"), isPureText(), isEnhancedImage(), isSmartDecision(), blockedReasons);

        AgentSseBridge emitter = getStreamBridge();
        if (emitter != null) {
            try {
                if (!allowedCalls.isEmpty()) {
                    for (AssistantMessage.ToolCall tc : allowedCalls) {
                        String safeHint = buildSafeToolHint(tc);
                        emitter.emit("thinking", safeHint);
                    }
                } else if (!requestedCalls.isEmpty()) {
                    String blockedName = friendlyToolName(requestedCalls.get(0).name());
                    String blockedReason = blockedReasons.isEmpty() ? "GUARDED" : blockedReasons.get(0);
                    emitter.emit("thinking", "已拦截工具 " + blockedName + "（" + blockedReason + "）");
                }
            } catch (Exception ignored) {}
        }

        if (allowedCalls.isEmpty()) {
            if (isPureText() && !requestedCalls.isEmpty() && blockedByPureTextImageOnly) {
                setState(AgentState.FINISHED);
                getMessageList().add(new AssistantMessage("当前为纯文本模式，已按文本方式回答，不调用图片工具。"));
                return "工具调用被拦截：PURE_TEXT_MODE";
            }
            if (getState() != AgentState.FINISHED) {
                setMessageList(new ArrayList<>(getMessageList()));
            }
            String reason = blockedReasons.isEmpty() ? (requestedCalls.isEmpty() ? "NO_TOOL_CALL" : "GUARDED") : blockedReasons.get(0);
            return "工具调用被策略拦截：" + reason;
        }

        ChatResponse guardedToolCallResponse = new ChatResponse(List.of(new Generation(new AssistantMessage("", Map.of(), allowedCalls))));

        org.springframework.ai.chat.prompt.Prompt prompt = new org.springframework.ai.chat.prompt.Prompt(
                getMessageList(),
                org.springframework.ai.model.tool.ToolCallingChatOptions.builder()
                        .toolCallbacks(availableTools)
                        .internalToolExecutionEnabled(false)
                        .build());
        final String capturedUserId = com.lin.aiagent.support.context.UserContextHolder.getCurrentUserId();
        ToolExecutionResult toolExecutionResult;
        try {
            toolExecutionResult = CompletableFuture
                    .supplyAsync(() -> {
                        if (capturedUserId != null && !capturedUserId.isBlank()) {
                            com.lin.aiagent.support.context.UserContextHolder.setCurrentUserId(capturedUserId);
                        }
                        try {
                            return toolCallingManager.executeToolCalls(prompt, guardedToolCallResponse);
                        } finally {
                            com.lin.aiagent.support.context.UserContextHolder.clear();
                        }
                    })
                    .get(TOOL_EXECUTION_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            log.error("[ToolOrchestrator] tool execution timed out after {} ms", TOOL_EXECUTION_TIMEOUT_MS, e);
            setState(AgentState.FINISHED);
            Thread.currentThread().interrupt();
            try {
                AgentSseBridge timeoutEmitter = getStreamBridge();
                if (timeoutEmitter != null) {
                    timeoutEmitter.emit("thinking", "工具调用超时，已终止本轮执行并返回当前结果。");
                }
            } catch (Exception ignored) {}
            getMessageList().add(new AssistantMessage("工具调用超时，已终止本轮执行。请缩小范围后重试。"));
            return "工具调用超时：TOOL_TIMEOUT";
        } catch (Exception e) {
            log.error("[ToolOrchestrator] tool execution failed", e);
            setState(AgentState.FINISHED);
            try {
                AgentSseBridge errorEmitter = getStreamBridge();
                if (errorEmitter != null) {
                    errorEmitter.emit("thinking", "工具调用失败，已触发熔断并返回当前结果。");
                }
            } catch (Exception ignored) {}
            getMessageList().add(new AssistantMessage("工具调用失败，已触发熔断。请稍后重试。"));
            return "工具调用失败：TOOL_EXECUTION_ERROR";
        }
        setMessageList(toolExecutionResult.conversationHistory());

        ToolResponseMessage toolResponseMessage =
                (ToolResponseMessage) CollUtil.getLast(toolExecutionResult.conversationHistory());
        incrementExecutedToolCounts(toolResponseMessage);

        int rawCandidateCount = countRawImageCandidatesFromHistory();
        int dedupedImageCount = countCollectedImageUrls();
        String verifiedPassUrls = collectVerifiedPassImageUrlsTextFromHistory();
        int verifiedPassCount = StrUtil.isBlank(verifiedPassUrls) ? 0 : verifiedPassUrls.split("\\n").length;
        log.info("[ImageOrchestrator] rawCandidates={}, dedupedImages={}, verifiedPassImages={}, executedSearchImagesCalls={}",
                rawCandidateCount, dedupedImageCount, verifiedPassCount, countToolCallsInCurrentRound("searchimages"));

        boolean verifiedImageReady = false;
        List<AssistantMessage.ToolCall> verifiedPassUrlList = new ArrayList<>();
        List<String> verifiedPassUrlStrList = new ArrayList<>();
        if (isMustHaveImage()) {
            for (ToolResponseMessage.ToolResponse response : toolResponseMessage.getResponses()) {
                if (response.name() != null && response.name().equalsIgnoreCase("verifyImages")) {
                    verifiedPassUrlStrList.addAll(extractVerifiedPassUrls(response.responseData()));
                }
            }
            verifiedPassUrlStrList = verifiedPassUrlStrList.stream().filter(StrUtil::isNotBlank).distinct().collect(Collectors.toList());
            verifiedImageReady = !verifiedPassUrlStrList.isEmpty();
        }

        // 检测 saveMemory 工具结果，发送 memory_saved SSE 事件
        AgentSseBridge memoryEmitter = getStreamBridge();
        log.info("[AgentMemoryTool] act() memory check: emitter={}, responses={}", memoryEmitter != null, toolResponseMessage.getResponses().size());
        if (memoryEmitter != null) {
            for (ToolResponseMessage.ToolResponse response : toolResponseMessage.getResponses()) {
                log.info("[AgentMemoryTool] checking response: name={} data={}", response.name(), response.responseData());
                String rawData = response.responseData();
                if (rawData == null) continue;
                // strip surrounding quotes if present (tool response may be JSON-string-encoded)
                String data = rawData.startsWith("\"") && rawData.endsWith("\"")
                        ? rawData.substring(1, rawData.length() - 1) : rawData;
                if (data.startsWith("MEMORY_SAVED:")) {
                    String savedContent = data.substring("MEMORY_SAVED:".length()).trim();
                    try {
                        memoryEmitter.emit("memory_saved", savedContent);
                        log.info("[AgentMemoryTool] SSE memory_saved sent: {}", savedContent);
                    } catch (Exception ex) {
                        log.warn("[AgentMemoryTool] memory_saved SSE failed: {}", ex.getMessage());
                    }
                }
            }
        }

        if (verifiedImageReady) {
            setState(AgentState.FINISHED);
            String verifiedSummary = verifiedPassUrlStrList.stream()
                    .limit(3)
                    .collect(Collectors.joining("\n"));
            getMessageList().add(new AssistantMessage("以下为已通过核验的图片链接：\n" + verifiedSummary));
            log.info("[ToolOrchestrator] verifyImages produced pass images, stop further think/act loop, count={}", verifiedPassUrlStrList.size());
        }
        if (isPdfRequested() && dedupedImageCount >= REPORT_IMAGE_RISK_WARN_THRESHOLD) {
            log.warn("[ImageOrchestrator] high image count for report flow: dedupedImages={}，建议必要时拆分任务", dedupedImageCount);
            try {
                AgentSseBridge riskEmitter = getStreamBridge();
                if (riskEmitter != null) {
                    riskEmitter.emit("thinking", "⚠️ 当前图片较多（" + dedupedImageCount + "张），建议必要时缩小范围或拆分任务。");
                }
            } catch (Exception ignored) {}
        }

        boolean terminateToolCalled = toolResponseMessage.getResponses().stream()
                .anyMatch(response -> response.name().equals("doTerminate"));
        if (terminateToolCalled) {
            setState(AgentState.FINISHED);
        }

        String results = toolResponseMessage.getResponses().stream()
                .map(r -> {
                    String toolName = friendlyToolName(r.name());
                    String resultSummary = r.responseData();
                    // 截断过长的工具结果，避免 SSE 消息过大
                    if (resultSummary != null && resultSummary.length() > 200) {
                        resultSummary = resultSummary.substring(0, 200) + "...";
                    }
                    return "调用工具【" + toolName + "】" + (resultSummary != null && !resultSummary.isBlank() ? "，结果：" + resultSummary : "，执行完成");
                })
                .collect(Collectors.joining("\n"));
        // 工具执行结果只写日志，不推送到 SSE（避免把大段原始结果污染折叠框）
        log.info("[act] tool results: {}", results);
        // 向 SSE 只推送简短完成提示
        AgentSseBridge completionEmitter = getStreamBridge();
        if (completionEmitter != null) {
            try {
                String shortNames = toolResponseMessage.getResponses().stream()
                        .map(r -> friendlyToolName(r.name()))
                        .collect(Collectors.joining(", "));
                completionEmitter.emit("thinking", "\n✅ 【" + shortNames + "】执行完毕，正在整理结果...");
            } catch (Exception ignored) {}
        }
        return results;
    }

    private GuardDecision evaluateToolCallGuard(String toolName, String arguments) {
        String normalized = normalizeArgsForTool(toolName, arguments);
        String signature = (toolName == null ? "unknown" : toolName.toLowerCase()) + "|" + normalized;
        int count = toolSignatureCount.getOrDefault(signature, 0) + 1;
        toolSignatureCount.put(signature, count);
        if (signature.equals(lastToolSignature)) {
            consecutiveRepeatCount++;
        } else {
            lastToolSignature = signature;
            consecutiveRepeatCount = 1;
        }

        if (consecutiveRepeatCount >= MAX_CONSECUTIVE_REPEAT) {
            return new GuardDecision("CIRCUIT_BREAK", "DUPLICATE_CALL", signature, count, arguments);
        }
        if (count > MAX_SAME_SIGNATURE_CALL) {
            return new GuardDecision("BLOCK", "RETRY_LIMIT", signature, count, arguments);
        }

        String t = toolName == null ? "" : toolName.toLowerCase();
        if (isPureText() && (t.contains("searchimages") || t.contains("verifyimages"))) {
            return new GuardDecision("BLOCK", "PURE_TEXT_MODE", signature, count, arguments);
        }
        if (t.contains("verifyimages")) {
            String urls = readJsonText(arguments, "imageUrls");
            if (StrUtil.isBlank(urls)) {
                String collected = collectImageUrlsFromHistory();
                if (StrUtil.isBlank(collected)) {
                    return new GuardDecision("BLOCK", "EMPTY_IMAGE_URLS", signature, count, arguments);
                }
                String patched = patchJsonField(arguments, "imageUrls", collected);
                return new GuardDecision("ALLOW", "AUTO_PATCH_IMAGE_URLS", signature, count, patched);
            }
            if (StrUtil.isBlank(readJsonText(arguments, "topicKeyword"))) {
                String patched = patchJsonField(arguments, "topicKeyword", getLatestUserMessage());
                arguments = patched;
                normalized = normalizeArgsForTool(toolName, arguments);
                signature = (toolName == null ? "unknown" : toolName.toLowerCase()) + "|" + normalized;
                return new GuardDecision("ALLOW", "AUTO_PATCH_TOPIC", signature, count, patched);
            }
        }

        if (t.contains("searchimages")) {
            String q = normalizeSearchQuery(readJsonText(arguments, "query"));
            if (StrUtil.isBlank(q)) {
                return new GuardDecision("BLOCK", "EMPTY_QUERY", signature, count, arguments);
            }
            if (count > 1) {
                return new GuardDecision("BLOCK", "DUPLICATE_SEARCH_QUERY", signature, count, arguments);
            }
            int searchImagesCallCount = countToolCallsInCurrentRound("searchimages");
            if (searchImagesCallCount > MAX_SEARCH_IMAGES_CALL_PER_ROUND) {
                return new GuardDecision("BLOCK", "SEARCH_IMAGES_ROUND_LIMIT", signature, count, arguments);
            }
        }

        return new GuardDecision("ALLOW", "OK", signature, count, arguments);
    }

    private TaskStage determineStage() {
        return TaskStage.COLLECTING_CONTENT;
    }

    private boolean isPdfRequested() {
        for (Message msg : getMessageList()) {
            if (msg instanceof UserMessage) {
                String t = msg.getText() == null ? "" : msg.getText().toLowerCase();
                return t.contains("pdf") || t.contains("生成pdf") || (t.contains("生成") && (t.contains("文档") || t.contains("报告")));
            }
        }
        return false;
    }

    private void incrementExecutedToolCounts(ToolResponseMessage toolResponseMessage) {
        if (toolResponseMessage == null) {
            return;
        }
        for (ToolResponseMessage.ToolResponse response : toolResponseMessage.getResponses()) {
            String name = response.name() == null ? "" : response.name().toLowerCase();
            if (!name.isBlank()) {
                toolExecutionCount.merge(name, 1, Integer::sum);
            }
        }
    }

    private int countToolCallsInCurrentRound(String toolNamePart) {
        String keyword = toolNamePart == null ? "" : toolNamePart.toLowerCase();
        if (keyword.isBlank()) {
            return 0;
        }
        return toolExecutionCount.entrySet().stream()
                .filter(entry -> entry.getKey().contains(keyword))
                .mapToInt(Map.Entry::getValue)
                .sum();
    }

    private String normalizeArgsForTool(String toolName, String arguments) {
        String t = toolName == null ? "" : toolName.toLowerCase();
        if (t.contains("searchimages")) {
            return normalizeSearchQuery(readJsonText(arguments, "query"));
        }
        if (t.contains("verifyimages")) {
            String urls = readJsonText(arguments, "imageUrls");
            return StrUtil.blankToDefault(urls, "").replaceAll("\\s+", "");
        }
        return StrUtil.blankToDefault(arguments, "").replaceAll("\\s+", "");
    }

    private String normalizeSearchQuery(String query) {
        if (query == null) return "";
        String q = query.toLowerCase().trim().replaceAll("\\s+", " ");
        q = q.replace(" 图片", "").replace(" image", "").replace(" photos", "").replace(" photo", "");
        return q.trim();
    }

    private String readJsonText(String arguments, String key) {
        if (StrUtil.isBlank(arguments)) return "";
        try {
            JsonNode node = OBJECT_MAPPER.readTree(arguments);
            return node.path(key).asText("");
        } catch (Exception e) {
            return "";
        }
    }

    private String patchJsonField(String arguments, String key, String value) {
        if (StrUtil.isBlank(arguments)) return arguments;
        try {
            JsonNode node = OBJECT_MAPPER.readTree(arguments);
            if (node instanceof ObjectNode objectNode) {
                objectNode.put(key, value);
                return OBJECT_MAPPER.writeValueAsString(objectNode);
            }
        } catch (Exception ignored) {}
        return arguments;
    }

    private boolean shouldSuggestImageForQuery(String query) {
        if (StrUtil.isBlank(query)) return false;
        if (!hasImageIntent(query)) {
            return false;
        }
        String q = query.toLowerCase();
        String[] imageIntentKeywords = {"介绍", "人物", "明星", "学校", "大学", "景点", "城市", "产品", "品牌", "美食", "餐厅", "旅游", "博物馆", "球队", "汽车", "手机", "建筑"};
        for (String k : imageIntentKeywords) {
            if (q.contains(k)) return true;
        }
        return false;
    }

    private boolean shouldAllowImageToolsForCurrentQuery(boolean pdfRequested, boolean isVisionMode) {
        if (isVisionMode || pdfRequested) {
            return true;
        }
        if (isPureText()) {
            return false;
        }
        String latestUserMessage = getLatestUserMessage();
        if (!hasImageIntent(latestUserMessage)) {
            return false;
        }
        return isEnhancedImage() || shouldSuggestImageForQuery(latestUserMessage);
    }

    private boolean hasImageIntent(String query) {
        if (StrUtil.isBlank(query)) {
            return false;
        }
        String q = query.toLowerCase();
        String[] explicitNoImageKeywords = {"不要生成图片", "不要图片", "无需图片", "纯文本", "text only", "no image", "without image"};
        for (String k : explicitNoImageKeywords) {
            if (q.contains(k)) {
                return false;
            }
        }
        String[] explicitImageKeywords = {"图片", "配图", "找图", "搜图", "image", "images", "photo", "photos", "插图", "海报", "截图"};
        for (String k : explicitImageKeywords) {
            if (q.contains(k)) {
                return true;
            }
        }
        return false;
    }

    private boolean isConservativeAllowedTool(String toolNameLower) {
        return toolNameLower.contains("searchweb")
                || toolNameLower.contains("searchllmcontext")
                || toolNameLower.contains("searchnews")
                || toolNameLower.contains("searchplaces")
                || toolNameLower.contains("searchimages")
                || toolNameLower.contains("verifyimages")
                || toolNameLower.contains("doterminate")
                || toolNameLower.contains("terminate")
                || toolNameLower.contains("time");
    }

    private String getLatestUserMessage() {
        String latest = "";
        for (Message msg : getMessageList()) {
            if (msg instanceof UserMessage && msg.getText() != null) {
                latest = msg.getText();
            }
        }
        return latest;
    }

    private record GuardDecision(String decision, String reason, String signature, int callCount, String patchedArguments) {}

    private String buildSafeToolHint(AssistantMessage.ToolCall toolCall) {
        String toolName = friendlyToolName(toolCall == null ? null : toolCall.name());
        String summary = summarizeToolArguments(toolCall == null ? null : toolCall.name(), toolCall == null ? null : toolCall.arguments());
        return summary.isBlank()
                ? "[调用工具: " + toolName + "]"
                : "[调用工具: " + toolName + "] " + summary;
    }

    private String summarizeToolArguments(String toolName, String arguments) {
        if (StrUtil.isBlank(arguments)) {
            return "";
        }
        String lowerName = toolName == null ? "" : toolName.toLowerCase();
        try {
            JsonNode node = OBJECT_MAPPER.readTree(arguments);
            if (lowerName.contains("verifyimages")) {
                int imageCount = countUrls(node.path("imageUrls").asText(""));
                return "{\"imageCount\":" + imageCount + "}";
            }
            if (lowerName.contains("search")) {
                String query = sanitizeInline(firstNonBlank(
                        node.path("query").asText(""),
                        node.path("message").asText(""),
                        node.path("keyword").asText(""),
                        node.path("topic").asText("")));
                if (!query.isBlank()) {
                    return "{\"query\":\"" + StrUtil.maxLength(query, 80) + "\"}";
                }
            }
        } catch (Exception ignored) {
            // 非 JSON 参数走兜底
        }
        return "{\"args\":\"" + StrUtil.maxLength(sanitizeInline(arguments), 80) + "\"}";
    }

    private int countUrls(String text) {
        if (StrUtil.isBlank(text)) {
            return 0;
        }
        int count = 0;
        Matcher matcher = HTTP_URL_PATTERN.matcher(text);
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    private String sanitizeInline(String text) {
        if (text == null) {
            return "";
        }
        return text
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replaceAll("[\\r\\n\\t]+", " ")
                .trim();
    }

    private String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }
        for (String value : values) {
            if (StrUtil.isNotBlank(value)) {
                return value;
            }
        }
        return "";
    }

    /**
     * 将工具方法名转换为用户友好的中文描述
     */
    private String friendlyToolName(String name) {
        if (name == null) return "未知工具";
        return switch (name) {
            case "webSearch", "searchWeb" -> "网络搜索";
            case "searchImage", "imageSearch" -> "图片搜索";
            case "searchNews", "newsSearch" -> "新闻搜索";
            case "searchPlaces", "amapSearch" -> "地点搜索";
            case "webScraping", "scrapeWeb" -> "网页抓取";
            case "readFile", "fileRead" -> "读取文件";
            case "writeFile", "fileWrite" -> "写入文件";
            case "downloadResource" -> "下载资源";
            case "terminalOperation" -> "终端命令";
            case "doTerminate", "terminate" -> "结束任务";
            case "searchLlmContext" -> "语义检索";
            case "timeTool", "getTime" -> "获取时间";
            case "verifyImages" -> "视觉鉴真";
            default -> name;
        };
    }

    /**
     * Reflexion：对最终答案进行自我评估，评分不足时重新生成并推送改进答案。
     * 将工具返回的事实数据注入评估上下文，避免评估器依赖过期训练知识。
     */
    private String reflexion(String draft, String userQuery, String toolFacts, AgentSseBridge emitter) {
        try {
            String scorePrompt = "你是一位严格的答案质量评审员。\n"
                    + "用户问题：" + userQuery + "\n"
                    + "工具返回的事实（以此为准，优先于训练知识）：\n" + toolFacts + "\n\n"
                    + "当前答案：\n" + draft + "\n\n"
                    + "请从以下维度打分（1-5分，5分最好）：\n"
                    + "1. 准确性：答案是否与工具事实一致、无幻觉\n"
                    + "2. 完整性：是否充分回答了用户问题\n"
                    + "3. 简洁性：是否冗余、重复\n\n"
                    + "输出格式（仅输出这一行，不要其他文字）：\n"
                    + "SCORE:<综合分1-5> REASON:<一句话说明主要不足>";

            String evaluation = getChatClient().prompt()
                    .user(scorePrompt)
                    .call()
                    .content();

            if (evaluation == null || evaluation.isBlank()) return draft;

            int score = extractScore(evaluation);
            log.info("[Reflexion] score={} eval={}", score, StrUtil.maxLength(evaluation, 120));

            if (score >= 4) return draft; // 质量足够，直接采用

            // 质量不足：重新生成改进版本
            log.info("[Reflexion] score<4, regenerating improved answer");
            String reason = evaluation.replaceAll("SCORE:\\d+\\s*REASON:", "").trim();

            String improvePrompt = "用户问题：" + userQuery + "\n"
                    + "工具返回的事实（以此为准）：\n" + toolFacts + "\n\n"
                    + "当前答案存在不足：" + reason + "\n\n"
                    + "请严格基于工具事实，输出一个更准确、完整、简洁的改进答案。直接输出答案正文，不要前缀。";

            // 发 clear_chunks 清除旧答案，准备流式推送改进版
            try {
                emitter.emit("clear_chunks", "reflexion");
            } catch (Exception ignored) {}

            StringBuilder improvedText = new StringBuilder();
            Iterable<ChatResponse> improvedStream = getChatClient().prompt()
                    .user(improvePrompt)
                    .stream()
                    .chatResponse()
                    .toIterable();

            for (ChatResponse resp : improvedStream) {
                if (resp.getResult() == null || resp.getResult().getOutput() == null) continue;
                String piece = resp.getResult().getOutput().getText();
                if (piece != null && !piece.isEmpty()) {
                    improvedText.append(piece);
                    String safe = piece.replaceAll("(?m)^(#{1,6})\\s+", "");
                    try {
                        emitter.emit("chunk", safe);
                    } catch (Exception ex) {
                        log.warn("[Reflexion] chunk send failed: {}", ex.getMessage());
                        break;
                    }
                }
            }
            String result = improvedText.toString().replaceAll("(?m)^(#{1,6})\\s+", "").trim();
            return result.isBlank() ? draft : result;

        } catch (Exception e) {
            log.warn("[Reflexion] failed, using original draft: {}", e.getMessage());
            return draft;
        }
    }

    private int extractScore(String evaluation) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("SCORE:(\\d)").matcher(evaluation);
        if (m.find()) {
            try { return Integer.parseInt(m.group(1)); } catch (NumberFormatException ignored) {}
        }
        return 5; // 解析失败默认视为质量好，不触发重生成
    }
}

