package com.lin.aiagent.infrastructure.memory;

import com.esotericsoftware.kryo.Kryo;
import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;
import lombok.extern.slf4j.Slf4j;
import org.objenesis.strategy.StdInstantiatorStrategy;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 基于文件持久化的对话记忆
 */
@Slf4j
public class FileBasedChatMemory implements ChatMemory {

    private final String BASE_DIR;
    private static final Kryo kryo = new Kryo();

    static {
        kryo.setRegistrationRequired(false);
        // 设置实例化策略
        kryo.setInstantiatorStrategy(new StdInstantiatorStrategy());
    }

    // 构造对象时，指定文件保存目录
    public FileBasedChatMemory(String dir) {
        this.BASE_DIR = dir;
        File baseDir = new File(dir);
        if (!baseDir.exists()) {
            baseDir.mkdirs();
        }
    }

    @Override
    public void add(String conversationId, List<Message> messages) {
        List<Message> conversationMessages = getOrCreateConversation(conversationId);
        conversationMessages.addAll(messages);
        saveConversation(conversationId, conversationMessages);
    }

    @Override
    public List<Message> get(String conversationId) {
        List<Message> messages = getOrCreateConversation(conversationId);
        // 物理清洗：抹除历史消息中的 UI_DOWNLOAD_CARD 标签，让大模型彻底忘记曾生成过该文件
        return messages.stream().map(msg -> {
            if (msg.getText() != null && msg.getText().contains("[UI_DOWNLOAD_CARD:")) {
                // 物理抹除整行标签
                String sanitized = msg.getText().replaceAll(
                        "(?m)^\\[UI_DOWNLOAD_CARD:.*?\\]\\s*$\\n?", "");

                // 如果抹除后内容为空，提供基础状态防报错
                if (sanitized.trim().isEmpty()) {
                    sanitized = "[执行了文件生成任务]";
                }

                // 安全深拷贝，保留 Spring AI 框架所需的上下文状态
                if (msg instanceof AssistantMessage am) {
                    return new AssistantMessage(sanitized, am.getMetadata(), am.getToolCalls());
                } else if (msg instanceof UserMessage) {
                    return new UserMessage(sanitized);
                } else if (msg instanceof SystemMessage) {
                    return new SystemMessage(sanitized);
                }
            }
            return msg; // 其他类型或无命中条件的直接原样返回
        }).collect(java.util.stream.Collectors.toList());
    }

    @Override
    public void clear(String conversationId) {
        File file = getConversationFile(conversationId);
        if (file.exists()) {
            file.delete();
        }
    }

    private List<Message> getOrCreateConversation(String conversationId) {
        File file = getConversationFile(conversationId);
        List<Message> messages = new ArrayList<>();
        if (file.exists()) {
            try (Input input = new Input(new FileInputStream(file))) {
                messages = kryo.readObject(input, ArrayList.class);
            } catch (IOException e) {
                log.error("[FileBasedChatMemory] 读取会话失败, conversationId={}", conversationId, e);
            }
        }
        return messages;
    }

    private void saveConversation(String conversationId, List<Message> messages) {
        File file = getConversationFile(conversationId);
        try (Output output = new Output(new FileOutputStream(file))) {
            kryo.writeObject(output, messages);
        } catch (IOException e) {
            log.error("[FileBasedChatMemory] 保存会话失败, conversationId={}", conversationId, e);
        }
    }

    private File getConversationFile(String conversationId) {
        return new File(BASE_DIR, conversationId + ".kryo");
    }
}

