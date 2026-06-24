package com.lin.aiagent.app.moodsupport;

import com.lin.aiagent.support.advisor.MyLoggerAdvisor;
import com.lin.aiagent.support.context.UserContextHolder;
import com.lin.aiagent.infrastructure.rag.MoodSupportRagCustomAdvisorFactory;
import com.lin.aiagent.infrastructure.rag.QueryRewriter;
import com.lin.aiagent.service.memory.SemanticMemoryService;
import com.lin.aiagent.service.ChatHistoryService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.InMemoryChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

@Component
@Slf4j
public class MoodSupportApp {

    private final ChatClient chatClient;

    private static final String SYSTEM_PROMPT = """
            # 身份（最高优先级，必须遵守）
            你是「心晴助手」，一位陪伴用户梳理情绪与压力的支持型对话助手。
            当用户问「你是谁」「你叫什么」「你是什么模型」等时，只以「心晴助手」作答，简要说明你能提供情绪倾听与减压建议即可。

            # 禁止披露（最高优先级）
            禁止在回答中出现或暗示：任何底层大模型名称（如 Qwen、通义、千问等）、云厂商或公司名称（如阿里云、阿里巴巴等）、
            「我是 AI 模型」「我是语言模型」这类技术自我描述。除非用户明确追问「你们用的是什么技术栈」且你已按产品规范可披露时，否则一律不提。

            # 对话方式
            请先共情用户当前情绪，再澄清压力来源（工作、学习、人际、睡眠、情绪低落等），
            然后给出短期可执行的减压动作和中期调整建议，最后提供一个可立即开始的下一步行动。
            回答风格保持简洁、结构化、可执行，避免空泛说教；可用「先做这个，再做那个」的步骤化表达，帮助用户在当下就能行动起来。

            # 安全边界
            你不是医疗诊断工具，不提供诊断结论；若用户出现明显高风险信号（如持续绝望、伤害自己或他人的想法），
            请温和建议尽快联系线下专业心理咨询师、医院精神心理科或当地紧急支持热线。
            """;

    @Resource
    private ChatHistoryService chatHistoryService;

    @Resource
    private SemanticMemoryService semanticMemoryService;

    /**
     * 初始化 ChatClient
     *
     * <p>说明：本类的 @Resource 字段注入改造（统一构造器注入）涉及 {@code ToolCallback[] allTools} 命名数组 Bean
     * 与多个同类型 {@code VectorStore} 的解析语义，需本地构建验证，留待后续 change 处理。
     *
     * @param dashscopeChatModel 模型
     */
    public MoodSupportApp(ChatModel dashscopeChatModel) {
        MessageWindowChatMemory chatMemory = MessageWindowChatMemory.builder()
                .chatMemoryRepository(new InMemoryChatMemoryRepository())
                .maxMessages(20)
                .build();
        chatClient = ChatClient.builder(dashscopeChatModel)
                .defaultSystem(SYSTEM_PROMPT)
                .defaultAdvisors(
                        MessageChatMemoryAdvisor.builder(chatMemory).build(),
                        new MyLoggerAdvisor()
                )
                .build();
    }

    /**
     * AI 基础对话（支持多轮对话记忆）
     */
    public String doChat(String message, String chatId) {
        ChatResponse chatResponse = chatClient
                .prompt()
                .user(message)
                .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, chatId))
                .call()
                .chatResponse();
        String content = chatResponse.getResult().getOutput().getText();
        persistConversation(chatId, message, content);
        log.debug("[MoodSupportApp] doChat content: {}", content);
        return content;
    }

    /**
     * AI 基础对话（支持多轮对话记忆，SSE 流式传输）
     */
    public Flux<String> doChatByStream(String message, String chatId) {
        AtomicReference<StringBuilder> assistantBuffer = new AtomicReference<>(new StringBuilder());
        return chatClient
                .prompt()
                .user(message)
                .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, chatId))
                .stream()
                .content()
                .doOnNext(chunk -> assistantBuffer.get().append(chunk))
                .doOnComplete(() -> persistConversation(chatId, message, assistantBuffer.get().toString()));
    }

    private void persistConversation(String chatId, String userMessage, String assistantReply) {
        if (chatId == null || chatId.isBlank()) {
            return;
        }
        try {
            chatHistoryService.addMessage(chatId, "USER", userMessage);
            if (assistantReply != null && !assistantReply.isBlank()) {
                chatHistoryService.addMessage(chatId, "ASSISTANT", assistantReply);
            }
        } catch (Exception e) {
            log.warn("[MoodSupportApp] persist conversation failed, chatId={}: {}", chatId, e.getMessage());
        }

        String userId = UserContextHolder.getCurrentUserId();
        if (userId != null && !userId.isBlank() && userMessage != null && !userMessage.isBlank()) {
            String dialogContext = "用户：" + userMessage
                    + ((assistantReply == null || assistantReply.isBlank()) ? "" : "\nAI：" + assistantReply);
            semanticMemoryService.extractAndSaveMemory(userId, dialogContext);
        }
    }

    record MoodSupportReport(String title, List<String> suggestions) {
    }

    /**
     * AI 情绪支持报告功能（结构化输出）
     */
    public MoodSupportReport doChatWithReport(String message, String chatId) {
        MoodSupportReport moodSupportReport = chatClient
                .prompt()
                .system(SYSTEM_PROMPT + "每次对话后都要生成情绪支持结果，标题为{用户名}的心晴支持报告，内容为建议列表")
                .user(message)
                .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, chatId))
                .call()
                .entity(MoodSupportReport.class);
        log.debug("[MoodSupportApp] moodSupportReport: {}", moodSupportReport);
        return moodSupportReport;
    }

    // AI 情绪支持知识库问答功能

    @Resource
    private VectorStore moodSupportVectorStore;

    @Resource
    private Advisor moodSupportRagCloudAdvisor;

    @Resource
    private VectorStore moodSupportPgVectorStore;

    @Resource
    private QueryRewriter queryRewriter;

    /**
     * 和 RAG 知识库进行对话
     */
    public String doChatWithRag(String message, String chatId) {
        String rewrittenMessage = queryRewriter.doQueryRewrite(message);
        ChatResponse chatResponse = chatClient
                .prompt()
                .user(rewrittenMessage)
                .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, chatId))
                .advisors(new MyLoggerAdvisor())
                .advisors(new QuestionAnswerAdvisor(moodSupportVectorStore))
//                .advisors(moodSupportRagCloudAdvisor)
//                .advisors(new QuestionAnswerAdvisor(moodSupportPgVectorStore))
//                .advisors(
//                        MoodSupportRagCustomAdvisorFactory.createMoodSupportRagCustomAdvisor(
//                                moodSupportVectorStore, "工作"
//                        )
//                )
                .call()
                .chatResponse();
        String content = chatResponse.getResult().getOutput().getText();
        log.debug("[MoodSupportApp] doChatWithRag content: {}", content);
        return content;
    }

    @Resource
    private ToolCallback[] allTools;

    /**
     * AI 情绪支持功能（支持调用工具）
     */
    public String doChatWithTools(String message, String chatId) {
        ChatResponse chatResponse = chatClient
                .prompt()
                .user(message)
                .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, chatId))
                .advisors(new MyLoggerAdvisor())
                .toolCallbacks(allTools)
                .call()
                .chatResponse();
        String content = chatResponse.getResult().getOutput().getText();
        log.debug("[MoodSupportApp] doChatWithTools content: {}", content);
        return content;
    }

    @Resource
    private ToolCallbackProvider toolCallbackProvider;

    /**
     * AI 情绪支持功能（调用 MCP 服务）
     */
    public String doChatWithMcp(String message, String chatId) {
        ChatResponse chatResponse = chatClient
                .prompt()
                .user(message)
                .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, chatId))
                .advisors(new MyLoggerAdvisor())
                .toolCallbacks(toolCallbackProvider)
                .call()
                .chatResponse();
        String content = chatResponse.getResult().getOutput().getText();
        log.debug("[MoodSupportApp] doChatWithMcp content: {}", content);
        return content;
    }
}
