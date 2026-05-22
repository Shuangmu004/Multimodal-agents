package com.lin.aiagent.api.http;

import com.lin.aiagent.support.advisor.MyLoggerAdvisor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.InMemoryChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

/**
 * 通用聊天 Controller
 * 提供基于 POST + fetch ReadableStream 的 SSE 流式接口。
 * 注意：此接口使用内存级 ChatMemory，不做持久化。
 * LinManus Agent 的持久化由 ChatHistoryService 双表方案管理。
 */
@RestController
@RequestMapping("/chat")
@CrossOrigin(originPatterns = "*")
public class ChatController {

    private final ChatClient chatClient;

    public ChatController(ChatClient.Builder chatClientBuilder) {
        // 使用 Spring AI 内置内存存储，不依赖外部 ChatMemory Bean
        ChatMemory chatMemory = MessageWindowChatMemory.builder()
                .chatMemoryRepository(new InMemoryChatMemoryRepository())
                .maxMessages(20)
                .build();
        this.chatClient = chatClientBuilder
                .defaultAdvisors(
                        MessageChatMemoryAdvisor.builder(chatMemory).build(),
                        new MyLoggerAdvisor()
                )
                .build();
    }

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE + ";charset=UTF-8")
    public Flux<String> stream(@RequestBody ChatRequest request) {
        return chatClient
                .prompt()
                .user(request.prompt())
                .advisors(advisorSpec -> advisorSpec
                        .param(ChatMemory.CONVERSATION_ID, request.sessionId())
                )
                .stream()
                .content();
    }

    public record ChatRequest(String prompt, String sessionId) {}
}

