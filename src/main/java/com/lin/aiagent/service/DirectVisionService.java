package com.lin.aiagent.service;

import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import com.lin.aiagent.support.streaming.AgentSseBridge;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeType;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.scheduler.Schedulers;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.List;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.TimeoutException;

@Service
@Slf4j
public class DirectVisionService {

    private final ChatModel chatModel;
    private final OssService ossService;

    @Value("${spring.ai.dashscope.chat.vision-model:qwen3.5-plus}")
    private String visionModelName;

    private static final String DIRECT_VISION_SYSTEM_PROMPT = """
            你是一个专业的多模态图像识别助手。用户会提供一张图片和一个问题。
            你必须先提取可见事实，再做实体识别，不要直接猜结论。

            请严格按以下格式输出（自然语言，不要JSON）：
            1) 可见事实：列出3-6条仅来自图片可见内容的事实。
            2) 候选识别（Top3）：给出最可能的3个候选实体，每个候选都要带置信度（0-100）。
            3) 最终判断：
               - 若Top1置信度 >= 85：可给明确结论；
               - 若Top1置信度 70-84：使用“较可能是”；
               - 若Top1置信度 < 70：必须明确“暂无法确认”，并保留Top3候选。
            4) 依据说明：给出支撑Top1判断的2-4条关键依据。

            约束：
            - 不要输出JSON，不要输出字段模板。
            - 不要编造来源，不要无依据断言。
            - 信息不足时要明确说不确定。
            """;

    public DirectVisionService(ChatModel chatModel, OssService ossService) {
        this.chatModel = chatModel;
        this.ossService = ossService;
    }

    public Flux<ServerSentEvent<String>> runDirectVision(String message, String imageUrl, String conversationId, String userId) {
        return Flux.<ServerSentEvent<String>>create(sink -> {
                    AgentSseBridge bridge = new AgentSseBridge(sink);
                    Schedulers.boundedElastic().schedule(() -> {
                        if (userId != null && !userId.isBlank()) {
                            com.lin.aiagent.support.context.UserContextHolder.setCurrentUserId(userId);
                        }
                        try {
                            doRun(message, imageUrl, conversationId, bridge);
                        } finally {
                            com.lin.aiagent.support.context.UserContextHolder.clear();
                        }
                    });
                }, FluxSink.OverflowStrategy.BUFFER)
                .timeout(Duration.ofMillis(180000))
                .doOnError(TimeoutException.class, e -> log.warn("[DirectVision] SSE timeout conversationId={}", conversationId));
    }

    private void doRun(String message, String imageUrl, String conversationId, AgentSseBridge bridge) {
        String safeMessage = message == null || message.isBlank() ? "请识别这张图片" : message;
        String cleanImageUrl = sanitizeUrl(imageUrl);

        if (cleanImageUrl.isBlank() || !cleanImageUrl.startsWith("http")) {
            bridge.emit("error", "图片地址无效，请重新上传后重试");
            bridge.complete();
            return;
        }

        try {
            String normalizedImageUrl = normalizeImageToOss(cleanImageUrl);

            DashScopeChatOptions options = DashScopeChatOptions.builder()
                    .withModel(visionModelName)
                    .withInternalToolExecutionEnabled(false)
                    .build();
            options.setMultiModel(true);
            options.setIncrementalOutput(true);

            MimeType mimeType = MimeType.valueOf(detectMimeType(normalizedImageUrl));
            Media media = new Media(mimeType, URI.create(normalizedImageUrl));
            UserMessage userMessage = UserMessage.builder().text(safeMessage).media(media).build();
            Prompt prompt = new Prompt(List.of(new SystemMessage(DIRECT_VISION_SYSTEM_PROMPT), userMessage), options);

            log.info("[DirectVision] calling model={} mode=multimodal_streaming conversationId={} imageUrl={}",
                    visionModelName, conversationId, normalizedImageUrl);
            bridge.emit("thinking", "已连接，正在识别图片内容…");

            StringBuilder aggregated = new StringBuilder();
            int chunkCount = 0;

            for (ChatResponse chunkResponse : chatModel.stream(prompt).toIterable()) {
                if (chunkResponse == null || chunkResponse.getResult() == null || chunkResponse.getResult().getOutput() == null) {
                    continue;
                }
                String chunk = chunkResponse.getResult().getOutput().getText();
                if (chunk == null || chunk.isBlank()) {
                    continue;
                }
                aggregated.append(chunk);
                chunkCount++;
                bridge.emit("chunk", chunk);
            }

            String finalText = aggregated.toString().trim();
            log.info("[DirectVision] chunkCount={} aggregatedLength={} conversationId={}",
                    chunkCount, finalText.length(), conversationId);

            if (finalText.isBlank()) {
                finalText = "当前无法完成图像识别，请稍后重试。";
            }

            bridge.emit("result", finalText);
            bridge.emitData("[DONE]");
            bridge.complete();
        } catch (Exception e) {
            log.warn("[DirectVision] failed conversationId={} imageUrl={} err={}",
                    conversationId, cleanImageUrl, safeMsg(e.getMessage()));
            bridge.emit("error", "当前无法完成图像识别，请稍后重试。");
            bridge.complete();
        }
    }

    private String normalizeImageToOss(String sourceUrl) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(sourceUrl).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");

            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) {
                log.warn("[DirectVision] image download http status={}, keep original url", status);
                return sourceUrl;
            }

            String contentType = conn.getContentType();
            byte[] bytes;
            try (InputStream in = conn.getInputStream(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    baos.write(buffer, 0, n);
                    if (baos.size() > 30 * 1024 * 1024) {
                        break;
                    }
                }
                bytes = baos.toByteArray();
            }

            if (bytes.length < 1024) {
                log.warn("[DirectVision] downloaded bytes too small={}, keep original url", bytes.length);
                return sourceUrl;
            }

            String suffix = guessSuffix(sourceUrl, contentType);
            String ossUrl = ossService.uploadBytes(bytes, suffix, normalizeContentType(contentType, suffix));
            log.info("[DirectVision] normalized source image to oss, sourceUrl={}, ossUrl={}", sourceUrl, ossUrl);
            return ossUrl;
        } catch (Exception e) {
            log.warn("[DirectVision] normalize image failed, keep original url: {}", safeMsg(e.getMessage()));
            return sourceUrl;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private String normalizeContentType(String contentType, String suffix) {
        if (contentType != null && !contentType.isBlank()) {
            String lower = contentType.toLowerCase(Locale.ROOT);
            if (lower.contains("png")) return "image/png";
            if (lower.contains("gif")) return "image/gif";
            if (lower.contains("webp")) return "image/webp";
            if (lower.contains("jpeg") || lower.contains("jpg")) return "image/jpeg";
        }
        return detectMimeType("x" + suffix);
    }

    private String guessSuffix(String sourceUrl, String contentType) {
        String lowerUrl = sourceUrl == null ? "" : sourceUrl.toLowerCase(Locale.ROOT);
        if (lowerUrl.contains(".png")) return ".png";
        if (lowerUrl.contains(".gif")) return ".gif";
        if (lowerUrl.contains(".webp")) return ".webp";
        if (contentType != null) {
            String c = contentType.toLowerCase(Locale.ROOT);
            if (c.contains("png")) return ".png";
            if (c.contains("gif")) return ".gif";
            if (c.contains("webp")) return ".webp";
        }
        return ".jpg";
    }

    private String sanitizeUrl(String imageUrl) {
        if (imageUrl == null || imageUrl.isBlank()) return "";
        return imageUrl.trim();
    }

    private String detectMimeType(String imageUrl) {
        String lower = imageUrl == null ? "" : imageUrl.toLowerCase(Locale.ROOT);
        if (lower.contains(".png")) return "image/png";
        if (lower.contains(".gif")) return "image/gif";
        if (lower.contains(".webp")) return "image/webp";
        return "image/jpeg";
    }

    private String safeMsg(String s) {
        if (s == null || s.isBlank()) return "unknown";
        return s.length() > 200 ? s.substring(0, 200) : s;
    }
}
