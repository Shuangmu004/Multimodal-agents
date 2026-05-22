package com.lin.aiagent.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 生产级双表对话历史服务
 * - chat_sessions: 会话主表
 * - chat_messages: 消息明细表（明文，按时间正序；assistant 可带 thinking_trace JSON 数组）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatHistoryService {

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public record StoredMessage(String role, String content, String thinkingTraceJson) {}

    // ----------------------------------------------------------------
    // 查询历史消息，返回 Spring AI Message 列表（按 create_time 正序；不带入思考过程，避免污染模型上下文）
    // ----------------------------------------------------------------
    public List<Message> getHistory(String sessionId) {
        return loadStoredMessages(sessionId).stream()
                .map(row -> {
                    if ("ASSISTANT".equalsIgnoreCase(row.role())) {
                        return (Message) new AssistantMessage(row.content());
                    }
                    return (Message) new UserMessage(row.content());
                })
                .toList();
    }

    /** 供 REST 详情接口：含思考过程 */
    public List<Map<String, Object>> getHistoryDetailForApi(String sessionId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (StoredMessage row : loadStoredMessages(sessionId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", "ASSISTANT".equalsIgnoreCase(row.role()) ? "assistant" : "user");
            m.put("content", row.content() != null ? row.content() : "");
            List<String> steps = parseThinkingJson(row.thinkingTraceJson());
            m.put("thinkingSteps", steps);
            out.add(m);
        }
        return out;
    }

    private List<StoredMessage> loadStoredMessages(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return jdbcClient.sql("""
                    SELECT role, content, thinking_trace FROM chat_messages
                    WHERE session_id = ?
                    ORDER BY create_time ASC
                    """)
                    .param(sessionId)
                    .query((rs, rowNum) -> {
                        String role = rs.getString("role");
                        String content = rs.getString("content");
                        String thinking = rs.getString("thinking_trace");
                        if (rs.wasNull()) {
                            thinking = null;
                        }
                        return new StoredMessage(role, content, thinking);
                    })
                    .list();
        } catch (Exception e) {
            log.error("[ChatHistoryService] loadStoredMessages failed, sessionId={}", sessionId, e);
            return new ArrayList<>();
        }
    }

    private List<String> parseThinkingJson(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> list = objectMapper.readValue(json, new TypeReference<>() {
            });
            return list != null ? list : List.of();
        } catch (JsonProcessingException e) {
            log.warn("[ChatHistoryService] parse thinking_trace failed: {}", e.getMessage());
            return List.of();
        }
    }

    public void addMessage(String sessionId, String role, String content) {
        addMessage(sessionId, role, content, null);
    }

    public void addMessage(String sessionId, String role, String content, List<String> thinkingTrace) {
        if (sessionId == null || sessionId.isBlank()) {
            log.warn("[ChatHistoryService] addMessage skipped: sessionId is blank");
            return;
        }
        if (content == null) {
            content = "";
        }

        String thinkingJson = null;
        if (thinkingTrace != null && !thinkingTrace.isEmpty() && "ASSISTANT".equalsIgnoreCase(role)) {
            try {
                thinkingJson = objectMapper.writeValueAsString(thinkingTrace);
            } catch (JsonProcessingException e) {
                log.warn("[ChatHistoryService] serialize thinking_trace failed: {}", e.getMessage());
            }
        }

        try {
            String title = ("USER".equalsIgnoreCase(role) && !content.isBlank())
                    ? (content.length() > 40 ? content.substring(0, 40) + "\u2026" : content)
                    : "新对话";
            int sessionRows = jdbcClient.sql(
                    "INSERT INTO chat_sessions (id, title, create_time, update_time) " +
                            "VALUES (?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP) " +
                            "ON CONFLICT (id) DO UPDATE " +
                            "SET update_time = CURRENT_TIMESTAMP, " +
                            "title = CASE WHEN chat_sessions.title = '新对话' AND EXCLUDED.title <> '新对话' " +
                            "THEN EXCLUDED.title ELSE chat_sessions.title END")
                    .param(sessionId)
                    .param(title)
                    .update();
            if (sessionRows == 0) {
                log.warn("[ChatHistoryService] chat_sessions upsert affected 0 rows, sessionId={}", sessionId);
            } else {
                log.info("[ChatHistoryService] chat_sessions upsert ok, sessionId={}", sessionId);
            }
        } catch (Exception e) {
            log.error("[ChatHistoryService] chat_sessions upsert failed, sessionId={}", sessionId, e);
            return;
        }

        try {
            int msgRows = jdbcClient.sql(
                    "INSERT INTO chat_messages (session_id, role, content, thinking_trace, create_time) " +
                            "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)")
                    .param(sessionId)
                    .param(role.toUpperCase())
                    .param(content)
                    .param(thinkingJson)
                    .update();
            if (msgRows == 0) {
                log.warn("[ChatHistoryService] chat_messages insert affected 0 rows, sessionId={}, role={}",
                        sessionId, role);
            } else {
                log.info("[ChatHistoryService] saved message, sessionId={}, role={}, len={}, thinkingBlocks={}",
                        sessionId, role, content.length(), thinkingTrace != null ? thinkingTrace.size() : 0);
            }
        } catch (Exception e) {
            log.error("[ChatHistoryService] chat_messages insert failed, sessionId={}, role={}",
                    sessionId, role, e);
        }
    }

    public List<SessionDto> getSessionList() {
        try {
            return jdbcClient.sql("""
                    SELECT id, title, update_time
                    FROM chat_sessions
                    ORDER BY update_time DESC
                    LIMIT 50
                    """)
                    .query((rs, rowNum) -> new SessionDto(
                            rs.getString("id"),
                            rs.getString("title"),
                            rs.getObject("update_time", LocalDateTime.class)
                    ))
                    .list();
        } catch (Exception e) {
            log.error("[ChatHistoryService] getSessionList failed", e);
            return new ArrayList<>();
        }
    }

    public record SessionDto(String sessionId, String title, LocalDateTime updateTime) {}
}
