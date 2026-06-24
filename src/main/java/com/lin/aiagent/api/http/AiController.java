package com.lin.aiagent.api.http;

import com.lin.aiagent.agent.impl.SystemOperatorAgent;
import com.lin.aiagent.agent.impl.LinManus;
import com.lin.aiagent.app.moodsupport.MoodSupportApp;
import com.lin.aiagent.service.DirectVisionService;
import com.lin.aiagent.support.LinAgentConstants;
import com.lin.aiagent.support.web.ApiCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;

import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/ai")
@Slf4j
@RequiredArgsConstructor
public class AiController {

    private final MoodSupportApp moodSupportApp;
    private final ObjectProvider<LinManus> linManusProvider;
    private final ObjectProvider<SystemOperatorAgent> systemOperatorAgentProvider;
    private final DirectVisionService directVisionService;

    @GetMapping("/xinqing/chat/sync")
    public String doChatWithXinQingSync(String message, String chatId) {
        return moodSupportApp.doChat(message, chatId);
    }

    @GetMapping(value = "/xinqing/chat/sse", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> doChatWithXinQingSSE(String message, String chatId) {
        return moodSupportApp.doChatByStream(message, chatId);
    }

    @GetMapping(value = "/xinqing/chat/server_sent_event", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> doChatWithXinQingServerSentEvent(String message, String chatId) {
        return moodSupportApp.doChatByStream(message, chatId)
                .map(chunk -> ServerSentEvent.<String>builder().data(chunk).build())
                .onErrorResume(this::toErrorEvent);
    }

    @GetMapping(value = "/xinqing/chat/sse_emitter", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> doChatWithXinQingServerSseEmitter(String message, String chatId) {
        return moodSupportApp.doChatByStream(message, chatId)
                .map(chunk -> ServerSentEvent.<String>builder().data(chunk).build())
                .onErrorResume(this::toErrorEvent);
    }

    /**
     * 流式调用 Manus 超级智能体（支持多模态图片输入）
     */
    @GetMapping(value = "/manus/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> doChatWithManus(String message, String chatId, String imageUrl,
                                                           String imageGenMode, Boolean enhancedImage, Boolean pureText,
                                                           Boolean smartDecision, String userId,
                                                           ServerWebExchange exchange,
                                                           @RequestHeader(value = "X-User-Id", required = false) String xUserIdHeader) {
        String rawQuery = exchange.getRequest().getURI().getRawQuery();
        logIncomingMessageDiagnostics(message, exchange);
        String safeMessage = decodeMessageFromRawQuery(rawQuery, message);
        String normalizedMessage = normalizeIncomingMessage(safeMessage);
        String effectiveUserId = resolveEffectiveUserId(userId, chatId, xUserIdHeader);

        String mode = (imageGenMode == null || imageGenMode.isBlank()) ? "auto" : imageGenMode.toLowerCase();
        if (!"off".equals(mode) && !"on".equals(mode) && !"auto".equals(mode)) {
            mode = "auto";
        }

        boolean effectivePureText = "off".equals(mode);
        boolean effectiveEnhanced = "on".equals(mode);
        boolean effectiveSmartDecision = "auto".equals(mode);

        if (enhancedImage != null) {
            effectiveEnhanced = enhancedImage;
        }
        if (smartDecision != null) {
            effectiveSmartDecision = smartDecision;
        }
        if (pureText != null && pureText) {
            effectivePureText = true;
        }
        if (effectivePureText) {
            effectiveEnhanced = false;
            effectiveSmartDecision = false;
        }

        boolean imageUrlPresent = imageUrl != null && !imageUrl.isBlank();
        if (imageUrlPresent && shouldRouteToDirectVision(normalizedMessage)) {
            log.info("[VisionRoute] conversationId={} imageUrlPresent=true route=direct_vision reason=upload_and_recognition_query",
                    chatId);
            return directVisionService.runDirectVision(normalizedMessage, imageUrl, chatId, effectiveUserId)
                    .onErrorResume(this::toErrorEvent);
        }

        log.info("[VisionRoute] conversationId={} imageUrlPresent={} route=tool_chain reason=default",
                chatId, imageUrlPresent);
        log.info("[ImagePolicy] chatId={} mode={} => pureText={}, enhancedImage={}, smartDecision={}, mustHaveImage={}",
                chatId, mode, effectivePureText, effectiveEnhanced, effectiveSmartDecision, !effectivePureText && effectiveEnhanced);
        log.debug("[AiController] /manus/chat chatId={}, imageUrlPresent={}, imageGenMode={}, enhancedImage={}, pureText={}, smartDecision={}, userId={}",
                chatId, imageUrl != null && !imageUrl.isBlank(), imageGenMode, effectiveEnhanced, effectivePureText, effectiveSmartDecision, userId);

        LinManus agent = linManusProvider.getObject();
        agent.setConversationId(chatId);
        agent.setImageGenMode(mode);
        agent.setEnhancedImage(effectiveEnhanced);
        agent.setPureText(effectivePureText);
        agent.setSmartDecision(effectiveSmartDecision);
        if (imageUrl != null && !imageUrl.isBlank()) {
            agent.setImageUrl(imageUrl);
        }

        return agent.runStream(normalizedMessage, effectiveUserId)
                .onErrorResume(this::toErrorEvent);
    }

    @GetMapping(value = "/operator/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> doChatWithSystemOperator(String message, String chatId,
                                                                  @RequestHeader(value = "X-User-Id", required = false) String xUserIdHeader) {
        String effectiveUserId = resolveEffectiveUserId(null, chatId, xUserIdHeader);
        SystemOperatorAgent agent = systemOperatorAgentProvider.getObject();
        agent.setConversationId(chatId);
        return agent.runStream(message, effectiveUserId)
                .onErrorResume(this::toErrorEvent);
    }

    /**
     * 流式接口统一错误事件：以名为 {@code error} 的 SSE 事件发送 {@code {"code":..,"message":..}}，
     * 供前端一致解析，而非静默断流。
     */
    private Flux<ServerSentEvent<String>> toErrorEvent(Throwable e) {
        log.error("[AiController] streaming error", e);
        String payload = "{\"code\":" + ApiCode.INTERNAL_ERROR + ",\"message\":\"服务异常，请稍后再试\"}";
        return Flux.just(ServerSentEvent.<String>builder().event("error").data(payload).build());
    }

    private String resolveEffectiveUserId(String userIdParam, String chatId, String xUserIdHeader) {
        if (userIdParam != null && !userIdParam.isBlank()) {
            return userIdParam;
        }
        if (xUserIdHeader != null && !xUserIdHeader.isBlank()) {
            return xUserIdHeader;
        }
        if (chatId != null && !chatId.isBlank()) {
            return chatId;
        }
        return LinAgentConstants.DEFAULT_USER_ID;
    }

    private String decodeMessageFromRawQuery(String rawQuery, String fallback) {
        try {
            if (rawQuery == null || rawQuery.isBlank()) return fallback;
            for (String part : rawQuery.split("&")) {
                if (part.startsWith("message=")) {
                    String encoded = part.substring("message=".length());
                    boolean hasNonAscii = encoded.chars().anyMatch(c -> c > 127);
                    if (hasNonAscii) {
                        byte[] isoBytes = encoded.getBytes(StandardCharsets.ISO_8859_1);
                        String recovered = new String(isoBytes, StandardCharsets.UTF_8);
                        return URLDecoder.decode(recovered, StandardCharsets.UTF_8);
                    }
                    return URLDecoder.decode(encoded, StandardCharsets.UTF_8);
                }
            }
        } catch (Exception e) {
            log.warn("[AiController] decodeMessageFromRawQuery failed: {}", e.getMessage());
        }
        return fallback;
    }

    private void logIncomingMessageDiagnostics(String message, ServerWebExchange exchange) {
        if (!log.isDebugEnabled()) {
            return;
        }
        String raw = message == null ? "" : message;
        String uri = exchange.getRequest().getURI().getPath();
        String queryString = exchange.getRequest().getURI().getRawQuery();
        log.debug("[AiController] incoming message diagnostic uri={}, queryString={}, length={}, bytes(utf8)={}, preview={}",
                uri,
                queryString,
                raw.length(),
                raw.getBytes(StandardCharsets.UTF_8).length,
                raw.length() > 120 ? raw.substring(0, 120) + "..." : raw);
    }

    private String normalizeIncomingMessage(String message) {
        if (message == null) {
            return "";
        }
        String trimmed = message.trim();
        if (trimmed.isEmpty()) {
            return trimmed;
        }
        boolean hasCjk = trimmed.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
        if (hasCjk) {
            return trimmed;
        }

        String repaired = tryDecodeBySourceCharset(trimmed, StandardCharsets.ISO_8859_1);
        if (repaired != null) {
            return repaired;
        }
        Charset gbk;
        try {
            gbk = Charset.forName("GBK");
        } catch (Exception ignored) {
            return trimmed;
        }
        repaired = tryDecodeBySourceCharset(trimmed, gbk);
        return repaired != null ? repaired : trimmed;
    }

    private String tryDecodeBySourceCharset(String text, Charset sourceCharset) {
        try {
            String decoded = new String(text.getBytes(sourceCharset), StandardCharsets.UTF_8).trim();
            boolean decodedHasCjk = decoded.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
            if (decodedHasCjk) {
                log.info("[AiController] normalized potential mojibake message by charset {}", sourceCharset);
                return decoded;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private boolean shouldRouteToDirectVision(String message) {
        String text = message == null ? "" : message.trim().toLowerCase();
        if (text.isBlank()) return true;

        boolean asksSearchOrGeneration = containsAny(text,
                "搜图", "搜索图片", "找图", "配图", "下载图", "筛图", "生成pdf", "生成报告", "生成文档", "searchimages", "verifyimages");
        if (asksSearchOrGeneration) {
            return false;
        }

        return containsAny(text,
                "这是谁", "是谁", "这是什么", "是什么", "图里", "图片里", "看图", "识别", "角色", "人物", "描述这张图");
    }

    private boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
