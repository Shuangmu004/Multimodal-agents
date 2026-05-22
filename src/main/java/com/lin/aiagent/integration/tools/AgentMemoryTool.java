package com.lin.aiagent.integration.tools;

import com.lin.aiagent.support.context.UserContextHolder;
import com.lin.aiagent.service.memory.SemanticMemoryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

/**
 * MemGPT 式主动记忆工具。
 * Agent 可在对话中主动调用，决定何时记忆、召回或遗忘信息。
 */
@Component
@Slf4j
public class AgentMemoryTool {

    private final SemanticMemoryService memoryService;

    public AgentMemoryTool(SemanticMemoryService memoryService) {
        this.memoryService = memoryService;
    }

    private String getCurrentUserId() {
        return UserContextHolder.getCurrentUserId();
    }

    @Tool(name = "saveMemory", description = "主动保存一条重要信息到长期记忆。" +
            "当用户提到重要的个人信息、偏好、习惯、忌口、职业、地点等值得长期记住的事实时调用。" +
            "不要对普通对话内容或临时指令调用此工具。")
    public String saveMemory(
            @ToolParam(description = "要保存的记忆内容，用完整的中文描述，例如：用户饮食忌口：不吃香菜") String content) {
        String userId = getCurrentUserId();
        if (userId == null || userId.isBlank()) {
            return "MEMORY_SAVE_FAILED:用户未登录";
        }
        try {
            memoryService.addMemory(userId, content);
            log.info("[AgentMemoryTool] saveMemory userId={} content={}", userId, content);
            return "MEMORY_SAVED:" + content;
        } catch (Exception e) {
            log.warn("[AgentMemoryTool] saveMemory failed: {}", e.getMessage());
            return "MEMORY_SAVE_FAILED:" + e.getMessage();
        }
    }

    @Tool(name = "recallMemory", description = "主动从长期记忆中召回与当前问题相关的历史信息。" +
            "当需要回顾用户历史偏好、以往提到的事实，或用户问'你还记得...'时调用。")
    public String recallMemory(
            @ToolParam(description = "搜索关键词，用于匹配相关记忆，例如：饮食偏好、工作职业") String query) {
        String userId = getCurrentUserId();
        if (userId == null || userId.isBlank()) return "MEMORY_RECALL_FAILED:用户未登录";
        try {
            String recalled = memoryService.recallMemories(userId, query);
            if (recalled == null || recalled.isBlank()) return "MEMORY_RECALL_EMPTY:未找到相关记忆";
            log.info("[AgentMemoryTool] recallMemory userId={} query={} found={}chars",
                    userId, query, recalled.length());
            return "MEMORY_RECALLED:\n" + recalled;
        } catch (Exception e) {
            log.warn("[AgentMemoryTool] recallMemory failed: {}", e.getMessage());
            return "MEMORY_RECALL_FAILED:" + e.getMessage();
        }
    }

    @Tool(name = "deleteMemory", description = "主动删除一条过期或错误的记忆。" +
            "当用户明确说某条记忆不准确或要求忘记某件事时调用。先用 listMemories 找到记忆ID再删除。")
    public String deleteMemory(
            @ToolParam(description = "要删除的记忆ID，通过 listMemories 获取") String memoryId) {
        try {
            memoryService.deleteMemory(memoryId);
            log.info("[AgentMemoryTool] deleteMemory id={}", memoryId);
            return "MEMORY_DELETED:" + memoryId;
        } catch (Exception e) {
            log.warn("[AgentMemoryTool] deleteMemory failed: {}", e.getMessage());
            return "MEMORY_DELETE_FAILED:" + e.getMessage();
        }
    }

    @Tool(name = "listMemories", description = "列出用户最近保存的记忆列表（含ID）。" +
            "当用户询问'你记住了什么'或需要查找记忆ID时调用。")
    public String listMemories() {
        String userId = getCurrentUserId();
        if (userId == null || userId.isBlank()) return "MEMORY_LIST_FAILED:用户未登录";
        try {
            List<SemanticMemoryService.MemoryItem> items = memoryService.getRecentMemories(userId, 10);
            if (items.isEmpty()) return "MEMORY_LIST_EMPTY:暂无已保存的记忆";
            return "MEMORY_LIST:\n" + items.stream()
                    .map(item -> "[" + item.getId() + "] " + item.getContent())
                    .collect(Collectors.joining("\n"));
        } catch (Exception e) {
            return "MEMORY_LIST_FAILED:" + e.getMessage();
        }
    }
}
