package com.lin.aiagent.agent.base;

import cn.hutool.core.util.StrUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.aiagent.agent.model.AgentState;
import com.lin.aiagent.support.context.UserContextHolder;
import com.lin.aiagent.service.memory.SemanticMemoryService;
import com.lin.aiagent.service.memory.UserProfileService;
import com.lin.aiagent.service.ChatHistoryService;
import com.lin.aiagent.service.TextNormalizeService;
import com.lin.aiagent.support.streaming.AgentSseBridge;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.content.Media;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.util.MimeType;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 抽象基础代理类
 * 使用 ChatHistoryService 双表持久化替代旧的 Kryo/ChatMemory 方案。
 */
@Data
@Slf4j
public abstract class BaseAgent {

    private static final long STREAM_STEP_TIMEOUT_MS = 45000L;

    private String name;
    private String systemPrompt;
    private String nextStepPrompt;

    private AgentState state = AgentState.IDLE;
    private int currentStep = 0;
    private int maxSteps = 10;

    private org.springframework.ai.chat.client.ChatClient chatClient;
    private List<Message> messageList = new ArrayList<>();

    /** 双表持久化服务，由子类（LinManus）通过 setter 注入 */
    private ChatHistoryService chatHistoryService;

    /** 语义长期记忆服务，由子类通过 setter 注入（可选，为 null 时跳过） */
    private SemanticMemoryService semanticMemoryService;

    /** 文本规范化服务（可选） */
    private TextNormalizeService textNormalizeService;

    /** 用户结构化画像服务，由子类通过 setter 注入（可选，为 null 时跳过） */
    private UserProfileService userProfileService;

    /** 当前会话 ID，由前端 chatId / sessionId 透传 */
    private String conversationId;

    /**
     * 当前轮次的图片 URL（可选）。
     * 不为空时，UserMessage 会附带 Media 对象，并动态切换到视觉模型 qwen-vl-plus。
     */
    private String imageUrl;

    /** 图片策略开关：增强出图 */
    private boolean enhancedImage = false;
    /** 图片策略开关：纯文本优先（最高优先级） */
    private boolean pureText = false;
    /** 工具策略开关：智能决策 */
    private boolean smartDecision = true;
    /** 模式原始值：off/on/auto */
    private String imageGenMode = "auto";

    /**
     * 流式输出时注入的 SSE 桥接器（可选）。
     * ToolCallAgent.think() 在直接回答时会逐 chunk 推送，实现打字机效果。
     */
    private AgentSseBridge streamBridge;

    /** 标记 SSE 连接是否已完成\uff0c防御 ResponseBodyEmitter has already completed 错误 */
    private volatile boolean emitterCompleted = false;

    /**
     * 标记当前是否为最终回答轮次。
     * false（默认）：think() 用 thinking 事件推送思考过程。
     * true：think() 用 chunk 事件推送，触发前端打字机效果。
     * 在 ReActAgent.step() 中，act() 执行完毕后设为 true，
     * 代表下一次 think() 是基于工具结果的最终总结。
     */
    private boolean isFinalAnswer = false;

    // ----------------------------------------------------------------
    // 初始化：从数据库加载历史消息 + 追加本次用户输入
    // ----------------------------------------------------------------
    protected void initializeConversationMemory(String userPrompt) {
        List<Message> history = new ArrayList<>();
        if (chatHistoryService != null && StrUtil.isNotBlank(conversationId)) {
            List<Message> stored = chatHistoryService.getHistory(conversationId);
            if (stored != null && !stored.isEmpty()) {
                history.addAll(stored);
                log.info("[BaseAgent] loaded {} history messages, conversationId={}",
                        stored.size(), conversationId);
            }
        }
        this.messageList = history;

        // 语义记忆召回（右脑）+ 结构化画像注入（左脑）：动态组装个性化 System Prompt
        // 短期记忆用 conversationId，长期记忆用全局 userId（用户级隔离）
        String globalUserId = UserContextHolder.getCurrentUserId();
        if (globalUserId != null && !globalUserId.isBlank()) {
            try {
                StringBuilder personaContext = new StringBuilder();

                // 左脑：结构化画像精确约束（按全局 userId 查询）
                if (userProfileService != null) {
                    userProfileService.getProfile(globalUserId).ifPresent(profile -> {
                        String profileStr = profile.toPromptString();
                        if (!profileStr.isBlank()) {
                            personaContext.append("【用户精确约束】：").append(profileStr).append("\n");
                        }
                    });
                }

                // 右脑：语义记忆相关召回（按全局 userId 过滤）
                if (semanticMemoryService != null) {
                    String recalled = semanticMemoryService.recallMemories(globalUserId, userPrompt);
                    if (recalled != null && !recalled.isBlank()) {
                        personaContext.append("【召回的相关记忆】：\n").append(recalled).append("\n");
                    }
                }

                // 注入 System Prompt 头部
                if (personaContext.length() > 0) {
                    String injection = personaContext
                            + "请严格遵守以上约束，并结合记忆提供个性化回答。如果约束或记忆与当前问题无关，请忽略。\n\n";
                    String currentSystemPrompt = getSystemPrompt();
                    setSystemPrompt(injection + (currentSystemPrompt != null ? currentSystemPrompt : ""));
                    log.info("[BaseAgent] injected persona context ({} chars), globalUserId={}, conversationId={}",
                            personaContext.length(), globalUserId, conversationId);
                }
            } catch (Exception e) {
                log.warn("[BaseAgent] persona injection failed, skipping: {}", e.getMessage());
            }
        }

        // 构造本轮 UserMessage：有图片时附带 Media，并动态切换视觉模型
        if (StrUtil.isNotBlank(imageUrl)) {
            try {
                // 【多模态诊断】打印接收到的原始图片链接
                log.info("【多模态诊断】接收到前端传来的图片链接：{}", imageUrl);

                // 后端兜底：截断签名参数，确保传给大模型的是干净 URL
                String cleanImageUrl = imageUrl.contains("?")
                        ? imageUrl.substring(0, imageUrl.indexOf("?"))
                        : imageUrl;

                // 校验必须以 http/https 开头
                if (!cleanImageUrl.startsWith("http")) {
                    log.warn("[BaseAgent] imageUrl 格式不合法，跳过多模态: {}", cleanImageUrl);
                    this.messageList.add(new UserMessage(userPrompt));
                    return;
                }

                // 从 URL 推断图片 MIME 类型
                String lower = cleanImageUrl.toLowerCase();
                String mimeStr = lower.endsWith(".png") ? "image/png"
                        : lower.endsWith(".gif") ? "image/gif"
                        : lower.endsWith(".webp") ? "image/webp"
                        : "image/jpeg";

                // Spring AI 1.0.0 正式版：Media(MimeType, URI) + UserMessage.builder().media(Media...)
                Media media = new Media(MimeType.valueOf(mimeStr), new java.net.URI(cleanImageUrl));
                this.messageList.add(UserMessage.builder()
                        .text(userPrompt)
                        .media(media)
                        .build());
                log.info("[BaseAgent] multimodal message constructed, cleanImageUrl={}, mime={}", cleanImageUrl, mimeStr);
            } catch (Exception e) {
                log.warn("[BaseAgent] failed to attach image media, fallback to text-only: {}", e.getMessage());
                this.messageList.add(new UserMessage(userPrompt));
            }
        } else {
            this.messageList.add(new UserMessage(userPrompt));
        }
    }

    // ----------------------------------------------------------------
    // 持久化：将本轮新增的 USER + ASSISTANT 消息写入数据库
    // ----------------------------------------------------------------
    protected void persistConversationMemory(String userPrompt) {
        persistConversationMemory(userPrompt, null);
    }

    /**
     * @param thinkingTrace SSE 中收集的「深度思考」块（与前端 steps 对齐），仅随最后一条 assistant 落库
     */
    protected void persistConversationMemory(String userPrompt, List<String> thinkingTrace) {
        if (chatHistoryService == null || StrUtil.isBlank(conversationId)) {
            log.warn("[BaseAgent] skip persist: chatHistoryService={}, conversationId={}",
                    chatHistoryService == null ? "null" : "ok", conversationId);
            return;
        }
        try {
            // 保存用户输入
            chatHistoryService.addMessage(conversationId, "USER", userPrompt);
            // 保存最后一条 ASSISTANT 回复
            String assistantReply = messageList.stream()
                    .filter(m -> m instanceof AssistantMessage)
                    .map(Message::getText)
                    .filter(t -> t != null && !t.isBlank())
                    .reduce((a, b) -> b)
                    .orElse("");
            if (!assistantReply.isBlank()) {
                chatHistoryService.addMessage(conversationId, "ASSISTANT", assistantReply, thinkingTrace);
            }
            log.info("[BaseAgent] persisted conversation, conversationId={}, assistantLen={}, thinkingBlocks={}",
                    conversationId, assistantReply.length(), thinkingTrace == null ? 0 : thinkingTrace.size());
        } catch (Exception e) {
            log.error("[BaseAgent] persistConversationMemory failed, conversationId={}", conversationId, e);
        }

        // 异步提炼并保存语义记忆（不阻塞主流程），使用全局 userId
        // 传入「用户输入 + AI 回复」的完整对话摘要，让模型有足够上下文提炼有价值的信息
        if (semanticMemoryService != null && StrUtil.isNotBlank(userPrompt)) {
            String globalUserId = UserContextHolder.getCurrentUserId();
            if (globalUserId != null && !globalUserId.isBlank()) {
                // 拼接本轮完整对话：用户说了什么 + AI 回了什么
                String assistantReply = messageList.stream()
                        .filter(m -> m instanceof AssistantMessage)
                        .map(Message::getText)
                        .filter(t -> t != null && !t.isBlank())
                        .reduce((a, b) -> b)
                        .orElse("");
                String dialogContext = "用户：" + userPrompt
                        + (assistantReply.isBlank() ? "" : "\nAI：" + StrUtil.maxLength(assistantReply, 500));
                semanticMemoryService.extractAndSaveMemory(globalUserId, dialogContext);
            }
        }
    }

    // ----------------------------------------------------------------
    // 同步执行入口
    // ----------------------------------------------------------------
    public String run(String userPrompt) {
        if (this.state != AgentState.IDLE) {
            throw new RuntimeException("Cannot run agent from state: " + this.state);
        }
        if (StrUtil.isBlank(userPrompt)) {
            throw new RuntimeException("Cannot run agent with empty user prompt");
        }
        this.state = AgentState.RUNNING;
        initializeConversationMemory(userPrompt);
        List<String> results = new ArrayList<>();
        try {
            for (int i = 0; i < maxSteps && state != AgentState.FINISHED; i++) {
                currentStep = i + 1;
                log.info("Executing step {}/{}", currentStep, maxSteps);
                results.add("Step " + currentStep + ": " + step());
            }
            if (currentStep >= maxSteps) {
                state = AgentState.FINISHED;
                results.add("Terminated: Reached max steps (" + maxSteps + ")");
            }
            return String.join("\n", results);
        } catch (Exception e) {
            state = AgentState.ERROR;
            log.error("error executing agent", e);
            return "执行错误" + e.getMessage();
        } finally {
            cleanup();
        }
    }

    // ----------------------------------------------------------------
    // 流式执行入口（SSE / WebFlux）
    // ----------------------------------------------------------------
    public Flux<ServerSentEvent<String>> runStream(String userPrompt, String userId) {
        return runStream(userPrompt, userId, null);
    }

    /**
     * @param prependThinkingCapture 非空时先并入「深度思考」收集列表（供 LinManus 在子流中落库时带上编排阶段已推送的 thinking）
     */
    public Flux<ServerSentEvent<String>> runStream(String userPrompt, String userId, List<String> prependThinkingCapture) {
        return Flux.<ServerSentEvent<String>>create(sink -> {
                    sink.onDispose(() -> this.emitterCompleted = true);
                    List<String> thinkingCapture = new ArrayList<>();
                    if (prependThinkingCapture != null && !prependThinkingCapture.isEmpty()) {
                        thinkingCapture.addAll(prependThinkingCapture);
                    }
                    AgentSseBridge bridge = new AgentSseBridge(sink, thinkingCapture);
                    this.streamBridge = bridge;
                    final String capturedUserPrompt = userPrompt;
                    final String capturedUserId = userId;
                    Schedulers.boundedElastic().schedule(() -> {
                        if (capturedUserId != null && !capturedUserId.isBlank()) {
                            com.lin.aiagent.support.context.UserContextHolder.setCurrentUserId(capturedUserId);
                        }
                        try {
                            if (this.state != AgentState.IDLE) {
                                bridge.emit("error", "错误：无法从状态运行代理：" + this.state);
                                bridge.complete();
                                return;
                            }
                            if (StrUtil.isBlank(userPrompt)) {
                                bridge.emit("error", "错误：不能使用空提示词运行代理");
                                bridge.complete();
                                return;
                            }
                        } catch (Exception e) {
                            bridge.completeWithError(e);
                            return;
                        }

                        this.state = AgentState.RUNNING;
                        // 先推一条状态，避免长时间卡在 DB/记忆召回时前端无反馈（记忆召回含检索增强 LLM，可能很慢）
                        bridge.emit("thinking", "已连接，正在准备分析任务…");
                        initializeConversationMemory(userPrompt);
                        List<String> results = new ArrayList<>();
                        try {
                            for (int i = 0; i < maxSteps && state != AgentState.FINISHED; i++) {
                                currentStep = i + 1;
                                log.info("Executing step {}/{}", currentStep, maxSteps);
                                if (!emitterCompleted) {
                                    bridge.emit("thinking", "正在调用模型，分析任务中...");
                                }
                                String stepResult;
                                try {
                                    stepResult = CompletableFuture.supplyAsync(this::step)
                                            .get(STREAM_STEP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                                } catch (TimeoutException stepTimeoutEx) {
                                    log.warn("[SSE] step {} timed out after {} ms", currentStep, STREAM_STEP_TIMEOUT_MS, stepTimeoutEx);
                                    state = AgentState.FINISHED;
                                    messageList.add(new AssistantMessage("本轮处理超时，已提前结束。请缩小范围后重试。"));
                                    results.add("Step " + currentStep + ": TIMEOUT");
                                    break;
                                }
                                String result = "Step " + currentStep + ": " + stepResult;
                                results.add(result);
                                log.info(result);
                            }
                            if (currentStep >= maxSteps) {
                                state = AgentState.FINISHED;
                                results.add("Terminated: Reached max steps (" + maxSteps + ")");
                            }

                            String finalReply = messageList.stream()
                                    .filter(msg -> msg instanceof AssistantMessage)
                                    .map(msg -> ((AssistantMessage) msg).getText())
                                    .filter(text -> text != null && !text.isBlank())
                                    .reduce((first, second) -> second)
                                    .orElse("");

                            java.util.regex.Pattern downloadPattern = java.util.regex.Pattern
                                    .compile("/api/files/download\\?path=[^\\s\\n\\r\"\\\\]+");
                            StringBuilder downloadLinks = new StringBuilder();
                            for (Message msg : messageList) {
                                String msgText = msg.getText();
                                if (msgText == null) continue;
                                java.util.regex.Matcher dlMatcher = downloadPattern.matcher(msgText);
                                while (dlMatcher.find()) {
                                    String link = dlMatcher.group(0).trim().replaceAll("[\"\\\\]+$", "").trim();
                                    if (!link.isEmpty() && !downloadLinks.toString().contains(link)) {
                                        downloadLinks.append("\n").append(link);
                                    }
                                }
                            }
                            for (String stepResult : results) {
                                java.util.regex.Matcher dlMatcher = downloadPattern.matcher(stepResult);
                                while (dlMatcher.find()) {
                                    String link = dlMatcher.group(0).trim().replaceAll("[\"\\\\]+$", "").trim();
                                    if (!link.isEmpty() && !downloadLinks.toString().contains(link)) {
                                        downloadLinks.append("\n").append(link);
                                    }
                                }
                            }

                            if (finalReply.isBlank()) {
                                if (downloadLinks.length() > 0) {
                                    finalReply = "✅ 任务已全部完成！文件已为您准备好，请点击下方链接查看或下载。";
                                } else if (isPureText()) {
                                    finalReply = "当前为纯文本模式，已按文本方式回答。";
                                } else if (currentStep > 1) {
                                    finalReply = "本轮未产出有效结果，请尝试缩小问题范围或更换关键词后重试。";
                                }
                            }

                            if (isPureText()) {
                                finalReply = finalReply
                                        .replaceAll("!\\[[^\\]]*]\\([^)]+\\)", "")
                                        .replaceAll("(?mi)^\\s*\\*?\\s*▲\\s*图\\s*\\d+\\s*[：:].*\\*?\\s*$", "")
                                        .replaceAll("(?mi)^\\s*\\*?\\s*图\\s*\\d+\\s*[：:].*\\*?\\s*$", "")
                                        .replaceAll("(?mi)^\\s*\\*[^\\n]*图\\s*\\d+[^\\n]*\\*\\s*$", "")
                                        .replaceAll("\\n{3,}", "\\n\\n")
                                        .trim();
                            } else if (isEnhancedImage()) {
                                List<String> verifiedUrls = collectVerifiedPassImageUrlsFromHistory();
                                if (!verifiedUrls.isEmpty()) {
                                    int targetCount = extractRequestedImageCount(getLatestUserPromptText(), verifiedUrls.size());
                                    List<String> finalUrls = verifiedUrls.size() > targetCount
                                            ? new ArrayList<>(verifiedUrls.subList(0, targetCount))
                                            : verifiedUrls;
                                    finalReply = buildImageMarkdownBlock(finalUrls);
                                } else {
                                    List<String> ossUrls = collectOssImageUrlsForCurrentTurn();
                                    if (ossUrls.isEmpty()) {
                                        finalReply = "❌ 本轮为强制出图模式（mode=on），但未检索到可用图片（补搜已达上限）。请更换关键词后重试。";
                                    } else {
                                        int targetCount = extractRequestedImageCount(getLatestUserPromptText(), ossUrls.size());
                                        List<String> mergedUrls = mergeUniqueImageUrls(finalReply, ossUrls, targetCount);
                                        if (mergedUrls.isEmpty()) {
                                            finalReply = "❌ 本轮图片结果为空，请重试。";
                                        } else {
                                            String cleanBody = stripMarkdownImagesAndCaptions(finalReply);
                                            String imageMarkdown = buildImageMarkdownBlock(mergedUrls);
                                            String shortageHint = mergedUrls.size() < targetCount
                                                    ? "本轮仅找到 " + mergedUrls.size() + " 张通过核验且不重复的图片。"
                                                    : "";
                                            finalReply = (cleanBody == null ? "" : cleanBody.trim());
                                            if (!shortageHint.isBlank()) {
                                                finalReply = (finalReply.isBlank() ? "" : finalReply + "\n\n") + shortageHint;
                                            }
                                            if (!finalReply.isBlank()) {
                                                finalReply = finalReply + "\n\n" + imageMarkdown;
                                            } else {
                                                finalReply = imageMarkdown;
                                            }
                                        }
                                    }
                                }
                            }

                            if (textNormalizeService != null) {
                                finalReply = textNormalizeService.normalizeForFinal(finalReply);
                            }

                            finalReply = finalReply.replaceAll("(?m)^(#{1,6})\\s+", "");
                            finalReply = finalReply
                                    .replaceAll("([\\p{IsHan}])n{2,}([\\p{IsHan}A-Za-z0-9])", "$1 $2")
                                    .replaceAll("([。！？；：）】》”’.,!?;:)\\]}>])\\s*n{2,}(?=\\S)", "$1 ")
                                    .replaceAll("([\\p{IsHan}])n{1,2}(?=$|[\\s，。；：！？,.!?()（）【】\\[\\]{}<>“”‘’\"'])", "$1")
                                    .replaceAll("([。！？；：）】》”’.,!?;:)\\]}>])\\s*n{1,}(?=\\s|$)", "$1")
                                    .replaceAll("(^|[\\s，。；：！？,.!?()（）【】\\[\\]{}<>“”‘’\"'])n{1,}(?=$|[\\s，。；：！？,.!?()（）【】\\[\\]{}<>“”‘’\"'])", "$1")
                                    .trim();

                            String replyWithLinks = finalReply;
                            boolean pdfSuccess = (finalReply != null && finalReply.contains("PDF generated successfully"));
                            if (downloadLinks.length() > 0 && pdfSuccess) {
                                replyWithLinks = replyWithLinks + downloadLinks;
                            }

                            persistConversationMemory(capturedUserPrompt, thinkingCapture);

                            if (!replyWithLinks.isBlank() && !emitterCompleted) {
                                bridge.emit("result", replyWithLinks);
                            }
                            if (!emitterCompleted) {
                                bridge.emitData("[DONE]");
                            }
                            if (!emitterCompleted) {
                                bridge.complete();
                            }

                        } catch (Exception e) {
                            state = AgentState.ERROR;
                            log.error("error executing agent", e);
                            persistConversationMemory(capturedUserPrompt, thinkingCapture);
                            if (!emitterCompleted) {
                                bridge.emit("error", "执行错误：" + e.getMessage());
                                bridge.complete();
                            }
                        } finally {
                            com.lin.aiagent.support.context.UserContextHolder.clear();
                            cleanup();
                        }
                    });
                }, FluxSink.OverflowStrategy.BUFFER)
                .timeout(Duration.ofMillis(300000))
                .doOnError(TimeoutException.class, e -> log.warn("SSE stream timeout"))
                .doFinally(sig -> {
                    this.emitterCompleted = true;
                    if (this.state == AgentState.RUNNING) {
                        this.state = AgentState.FINISHED;
                    }
                });
    }

    public Flux<ServerSentEvent<String>> runStream(String userPrompt) {
        return runStream(userPrompt, com.lin.aiagent.support.context.UserContextHolder.getCurrentUserId());
    }

    protected List<String> collectOssImageUrlsForCurrentTurn() {
        List<String> all = collectVerifiedPassImageUrlsFromHistory();
        if (all.isEmpty()) {
            all = collectOssImageUrlsFromHistory();
        }
        if (all.isEmpty()) {
            return all;
        }

        String currentUserPrompt = "";
        for (int i = messageList.size() - 1; i >= 0; i--) {
            Message msg = messageList.get(i);
            if (msg instanceof UserMessage) {
                currentUserPrompt = msg.getText() == null ? "" : msg.getText();
                break;
            }
        }

        if (currentUserPrompt.isBlank()) {
            return all;
        }

        int currentTurnStart = -1;
        for (int i = messageList.size() - 1; i >= 0; i--) {
            Message msg = messageList.get(i);
            if (msg instanceof UserMessage) {
                String text = msg.getText() == null ? "" : msg.getText();
                if (text.equals(currentUserPrompt)) {
                    currentTurnStart = i;
                    break;
                }
            }
        }

        if (currentTurnStart < 0) {
            return all;
        }

        List<String> currentTurnUrls = new ArrayList<>();
        java.util.regex.Pattern p = java.util.regex.Pattern.compile("https?://[^\\s,\\]\\)\\\"]+", java.util.regex.Pattern.CASE_INSENSITIVE);
        for (int i = currentTurnStart; i < messageList.size(); i++) {
            Message msg = messageList.get(i);
            if (msg instanceof ToolResponseMessage toolMsg) {
                for (ToolResponseMessage.ToolResponse response : toolMsg.getResponses()) {
                    String data = response.responseData();
                    if (data == null || data.isBlank()) continue;
                    java.util.regex.Matcher m = p.matcher(data);
                    while (m.find()) {
                        String u = m.group().replaceAll("[\\\\\"',]+$", "");
                        String lower = u.toLowerCase();
                        if ((lower.contains("oss") || lower.contains("aliyuncs.com")) && !currentTurnUrls.contains(u)) {
                            currentTurnUrls.add(u);
                        }
                    }
                }
                continue;
            }
            String text = msg == null ? null : msg.getText();
            if (text == null || text.isBlank()) continue;
            java.util.regex.Matcher m = p.matcher(text);
            while (m.find()) {
                String u = m.group().replaceAll("[\\\\\"',]+$", "");
                String lower = u.toLowerCase();
                if ((lower.contains("oss") || lower.contains("aliyuncs.com")) && !currentTurnUrls.contains(u)) {
                    currentTurnUrls.add(u);
                }
            }
        }

        return currentTurnUrls.isEmpty() ? all : currentTurnUrls;
    }

    protected List<String> collectOssImageUrlsFromHistory() {
        List<String> urls = new ArrayList<>();
        java.util.regex.Pattern p = java.util.regex.Pattern.compile("https?://[^\\s,\\]\\)\\\"]+", java.util.regex.Pattern.CASE_INSENSITIVE);
        for (Message msg : messageList) {
            if (msg instanceof ToolResponseMessage toolMsg) {
                for (ToolResponseMessage.ToolResponse response : toolMsg.getResponses()) {
                    String data = response.responseData();
                    if (data == null || data.isBlank()) continue;
                    java.util.regex.Matcher m = p.matcher(data);
                    while (m.find()) {
                        String u = m.group().replaceAll("[\\\\\"',]+$", "");
                        String lower = u.toLowerCase();
                        if ((lower.contains("oss") || lower.contains("aliyuncs.com")) && !urls.contains(u)) {
                            urls.add(u);
                        }
                    }
                }
                continue;
            }
            String text = msg == null ? null : msg.getText();
            if (text == null || text.isBlank()) continue;
            java.util.regex.Matcher m = p.matcher(text);
            while (m.find()) {
                String u = m.group().replaceAll("[\\\\\"',]+$", "");
                String lower = u.toLowerCase();
                if ((lower.contains("oss") || lower.contains("aliyuncs.com")) && !urls.contains(u)) {
                    urls.add(u);
                }
            }
        }
        return urls;
    }

    protected List<String> collectVerifiedPassImageUrlsFromHistory() {
        List<String> urls = new ArrayList<>();
        java.util.regex.Pattern fallback = java.util.regex.Pattern.compile("\\{[^\\n]*?\\\"url\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"[^\\n]*?\\\"pass\\\"\\s*:\\s*true[^\\n]*?}", java.util.regex.Pattern.CASE_INSENSITIVE);
        for (Message msg : messageList) {
            if (!(msg instanceof ToolResponseMessage toolMsg)) {
                continue;
            }
            for (ToolResponseMessage.ToolResponse response : toolMsg.getResponses()) {
                if (response.name() == null || !response.name().equalsIgnoreCase("verifyImages")) {
                    continue;
                }
                String responseData = response.responseData();
                if (responseData == null || responseData.isBlank()) {
                    continue;
                }
                boolean found = false;
                for (String line : responseData.split("\\r?\\n")) {
                    String t = line == null ? "" : line.trim();
                    if (t.isEmpty()) continue;
                    try {
                        JsonNode node = new ObjectMapper().readTree(t);
                        boolean pass = node.path("pass").asBoolean(false);
                        String url = node.path("url").asText("").trim();
                        if (pass && !url.isEmpty() && !urls.contains(url)) {
                            urls.add(url);
                            found = true;
                        }
                    } catch (Exception ignored) {
                    }
                }
                if (!found) {
                    java.util.regex.Matcher matcher = fallback.matcher(responseData);
                    while (matcher.find()) {
                        String url = matcher.group(1);
                        if (url != null && !url.isBlank() && !urls.contains(url.trim())) {
                            urls.add(url.trim());
                        }
                    }
                }
            }
        }
        return urls;
    }

    protected boolean containsMarkdownImage(String text) {
        if (text == null || text.isBlank()) return false;
        return java.util.regex.Pattern.compile("!\\[[^\\]]*]\\([^)]+\\)").matcher(text).find();
    }

    private String getLatestUserPromptText() {
        for (int i = messageList.size() - 1; i >= 0; i--) {
            Message msg = messageList.get(i);
            if (msg instanceof UserMessage) {
                return msg.getText() == null ? "" : msg.getText();
            }
        }
        return "";
    }

    private int extractRequestedImageCount(String prompt, int defaultCount) {
        if (prompt == null || prompt.isBlank()) {
            return Math.max(1, Math.min(4, defaultCount));
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)\\s*张").matcher(prompt);
        if (m.find()) {
            try {
                int v = Integer.parseInt(m.group(1));
                return Math.max(1, Math.min(6, v));
            } catch (Exception ignored) {
            }
        }
        return Math.max(1, Math.min(4, defaultCount));
    }

    private List<String> mergeUniqueImageUrls(String finalReply, List<String> fallbackUrls, int targetCount) {
        java.util.LinkedHashSet<String> unique = new java.util.LinkedHashSet<>();
        java.util.regex.Pattern p = java.util.regex.Pattern.compile("!\\[[^\\]]*]\\((https?://[^)]+)\\)");
        if (finalReply != null && !finalReply.isBlank()) {
            java.util.regex.Matcher m = p.matcher(finalReply);
            while (m.find()) {
                String url = m.group(1).trim();
                if (!url.isEmpty()) unique.add(url);
            }
        }
        if (fallbackUrls != null) {
            for (String url : fallbackUrls) {
                if (url != null && !url.isBlank()) {
                    unique.add(url.trim());
                }
                if (unique.size() >= targetCount) break;
            }
        }
        List<String> result = new ArrayList<>(unique);
        if (result.size() > targetCount) {
            return new ArrayList<>(result.subList(0, targetCount));
        }
        return result;
    }

    private String stripMarkdownImagesAndCaptions(String text) {
        if (text == null || text.isBlank()) return "";
        return text
                .replaceAll("(?m)^\\s*!\\[[^\\]]*]\\([^)]+\\)\\s*$", "")
                .replaceAll("(?mi)^\\s*\\*?\\s*▲\\s*图\\s*\\d+\\s*[：:].*\\*?\\s*$", "")
                .replaceAll("(?mi)^\\s*\\*?\\s*图\\s*\\d+\\s*[：:].*\\*?\\s*$", "")
                .replaceAll("\\n{3,}", "\\n\\n")
                .trim();
    }

    private String buildImageMarkdownBlock(List<String> urls) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < urls.size(); i++) {
            String url = urls.get(i);
            sb.append("![image-").append(i + 1).append("](").append(url).append(")");
            if (i < urls.size() - 1) {
                sb.append("\n\n");
            }
        }
        return sb.toString();
    }

    protected boolean isMustHaveImage() {
        return !isPureText() && isEnhancedImage();
    }

    public abstract String step();

    protected void cleanup() {
        this.currentStep = 0;
        this.state = AgentState.IDLE;
        this.messageList = new ArrayList<>();
        this.streamBridge = null;
        this.isFinalAnswer = false;
    }
}

