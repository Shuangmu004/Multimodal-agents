package com.lin.aiagent.config;

import com.lin.aiagent.service.OssService;
import com.lin.aiagent.service.RetrievalEnhancerService;
import com.lin.aiagent.integration.tools.*;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

/**
 * 集中的工具注册类
 */
@Configuration
public class ToolRegistration {

    @Value("${tavily.api-key}")
    private String searchApiKey;

    @Value("${spring.ai.dashscope.chat.vision-model:qwen3.5-plus}")
    private String visionModelName;

    @Value("${lin.agent.tools.terminal-enabled:true}")
    private boolean terminalToolsEnabled;

    @Bean
    public FileOperationTool fileOperationTool() {
        return new FileOperationTool();
    }

    @Bean
    public WebScrapingTool webScrapingTool() {
        return new WebScrapingTool();
    }

    @Bean
    public ResourceDownloadTool resourceDownloadTool() {
        return new ResourceDownloadTool();
    }

    @Bean
    public TerminalOperationTool terminalOperationTool() {
        return new TerminalOperationTool();
    }

    @Bean
    public TerminateTool terminateTool() {
        return new TerminateTool();
    }

    @Bean
    public TimeTool timeTool() {
        return new TimeTool();
    }

    @Bean
    public WebSearchTool webSearchTool(RetrievalEnhancerService retrievalEnhancerService) {
        return new WebSearchTool(searchApiKey, retrievalEnhancerService);
    }

    @Bean
    public NewsSearchTool newsSearchTool(RetrievalEnhancerService retrievalEnhancerService) {
        return new NewsSearchTool(searchApiKey, retrievalEnhancerService);
    }

    @Bean
    public VisionVerificationTool visionVerificationTool(ChatModel dashscopeChatModel) {
        return new VisionVerificationTool(dashscopeChatModel, visionModelName);
    }

    @Bean
    public ImageSearchTool imageSearchTool(OssService ossService,
                                           RetrievalEnhancerService retrievalEnhancerService) {
        return new ImageSearchTool(
                searchApiKey,
                ossService,
                retrievalEnhancerService
        );
    }

    @Bean
    public LlmContextSearchTool llmContextSearchTool() {
        return new LlmContextSearchTool(searchApiKey);
    }

    @Bean
    public ToolCallback[] allTools(FileOperationTool fileOperationTool,
                                   WebSearchTool webSearchTool,
                                   NewsSearchTool newsSearchTool,
                                   ImageSearchTool imageSearchTool,
                                   LlmContextSearchTool llmContextSearchTool,
                                   AmapPlacesSearchTool amapPlacesSearchTool,
                                   WebScrapingTool webScrapingTool,
                                   ResourceDownloadTool resourceDownloadTool,
                                   TerminalOperationTool terminalOperationTool,
                                   TerminateTool terminateTool,
                                   TimeTool timeTool,
                                   VisionVerificationTool visionVerificationTool,
                                   AgentMemoryTool agentMemoryTool) {
        List<Object> toolBeans = new ArrayList<>();
        toolBeans.add(fileOperationTool);
        toolBeans.add(webSearchTool);
        toolBeans.add(newsSearchTool);
        toolBeans.add(imageSearchTool);
        toolBeans.add(llmContextSearchTool);
        toolBeans.add(amapPlacesSearchTool);
        toolBeans.add(webScrapingTool);
        toolBeans.add(resourceDownloadTool);
        if (terminalToolsEnabled) {
            toolBeans.add(terminalOperationTool);
        }
        toolBeans.add(terminateTool);
        toolBeans.add(timeTool);
        toolBeans.add(visionVerificationTool);
        toolBeans.add(agentMemoryTool);
        return ToolCallbacks.from(toolBeans.toArray());
    }
}
