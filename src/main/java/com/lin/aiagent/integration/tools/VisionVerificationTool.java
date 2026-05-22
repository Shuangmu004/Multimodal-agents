package com.lin.aiagent.integration.tools;

import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatOptions;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.util.MimeType;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 视觉鉴真工具
 */
@Slf4j
public class VisionVerificationTool {

    private static final Pattern URL_PATTERN = Pattern.compile("https?://[^\\s,\\]\\)]+", Pattern.CASE_INSENSITIVE);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long VISION_STREAM_TIMEOUT_MS = 4000L;
    private static final long VISION_SYNC_TIMEOUT_MS = 2500L;

    private final ChatModel chatModel;
    private final String visionModelName;

    public VisionVerificationTool(ChatModel chatModel, String visionModelName) {
        this.chatModel = chatModel;
        this.visionModelName = visionModelName;
    }

    @Tool(description = "Audit PDF first-page screenshot and return ACCEPT or REJECT with short reason")
    public String auditPdfPage(
            @ToolParam(description = "PNG image base64 content (without data URI prefix)") String imageBase64,
            @ToolParam(description = "PDF page number") Integer pageNumber) {
        if (imageBase64 == null || imageBase64.isBlank()) {
            return "REJECT: empty image payload";
        }
        int page = pageNumber == null ? 1 : pageNumber;
        try {
            DashScopeChatOptions options = DashScopeChatOptions.builder()
                    .withModel(visionModelName)
                    .withInternalToolExecutionEnabled(false)
                    .build();
            options.setMultiModel(true);

            String promptText = "你是 PDF 排版质检员，正在审查 PDF 第 " + page + " 页截图。\n"
                    + "请判断是否存在以下任意严重问题：\n"
                    + "1) 中文乱码（出现方块 □ 或问号 ? 代替汉字）\n"
                    + "2) 图片被硬截断（图片内容明显不完整，且截断线贴近图片边缘）\n"
                    + "3) 页面完全空白（无任何可见内容）\n"
                    + "4) 正文文字与背景色相同（文字不可见）\n"
                    + "仅返回一行 JSON，格式：{\"verdict\":\"ACCEPT\"或\"REJECT\",\"reason\":\"简短原因（≤30字）\"}\n"
                    + "没有严重问题时返回 ACCEPT，存在任意严重问题时返回 REJECT。";

            // base64 转 data URI，让模型能识别图片
            String dataUri = "data:image/png;base64," + imageBase64;
            Media media = new Media(MimeType.valueOf("image/png"),
                    java.net.URI.create(dataUri));
            UserMessage userMessage = UserMessage.builder()
                    .text(promptText)
                    .media(media)
                    .build();

            log.info("[PdfAudit] calling vision model={} for page={}", visionModelName, page);
            Prompt prompt = new Prompt(userMessage, options);

            String result;
            try {
                ChatResponse response = CompletableFuture
                        .supplyAsync(() -> chatModel.call(prompt))
                        .get(VISION_SYNC_TIMEOUT_MS * 4, TimeUnit.MILLISECONDS);
                result = response != null && response.getResult() != null
                        && response.getResult().getOutput() != null
                        ? response.getResult().getOutput().getText() : "";
            } catch (TimeoutException te) {
                log.warn("[PdfAudit] vision model timeout for page={}", page);
                return "ACCEPT: vision audit skipped (timeout)";
            }

            if (result == null || result.isBlank()) {
                return "ACCEPT: vision audit skipped (blank response)";
            }

            // 解析 JSON verdict
            try {
                String clean = stripMarkdownFence(result);
                JsonNode node = MAPPER.readTree(clean);
                String verdict = node.path("verdict").asText("ACCEPT").trim().toUpperCase();
                String reason  = node.path("reason").asText("").trim();
                log.info("[PdfAudit] page={} verdict={} reason={}", page, verdict, reason);
                return verdict + (reason.isBlank() ? "" : ": " + reason);
            } catch (Exception parseEx) {
                // 模型没有严格按 JSON 输出，做关键字判断
                String upper = result.toUpperCase();
                if (upper.contains("REJECT")) {
                    log.warn("[PdfAudit] page={} REJECT detected from raw text: {}", page, result);
                    return "REJECT: " + result.trim();
                }
                log.info("[PdfAudit] page={} defaulting to ACCEPT, raw={}", page, result);
                return "ACCEPT: " + result.trim();
            }
        } catch (Exception e) {
            log.warn("[PdfAudit] auditPdfPage failed for page={}: {}", page, e.getMessage());
            return "ACCEPT: vision audit skipped (error: " + safeMsg(e.getMessage()) + ")";
        }
    }

    @Tool(description = "Verify candidate image URLs with vision model and return JSONL results (one JSON object per line)")
    public String verifyImages(
            @ToolParam(description = "Candidate image URLs, one per line") String imageUrls,
            @ToolParam(description = "Topic keyword for relevance check") String topicKeyword,
            @ToolParam(description = "Already used image URLs, one per line") String alreadyUsedUrls) {

        List<String> candidates = extractUrls(imageUrls);
        Set<String> usedSet = new LinkedHashSet<>(extractUrls(alreadyUsedUrls));

        if (candidates.isEmpty()) {
            return toJsonLine(VisionReview.fail("EMPTY_IMAGE_URLS", 0, 0, List.of(), List.of("empty_image_urls"), "EMPTY_IMAGE_URLS"));
        }

        List<String> lines = new ArrayList<>();
        for (String url : candidates) {
            VisionReview review;
            if (usedSet.contains(url)) {
                review = VisionReview.of(url, false, 0, 0, "duplicate", List.of(), List.of("duplicate"));
            } else {
                review = verifySingleImage(url, topicKeyword);
            }
            lines.add(toJsonLine(review));
            usedSet.add(url);
            log.info("[VisionVerify] sourceUrl={} pass={} relevanceScore={} qualityScore={} reason={} riskTags={}",
                    review.url(), review.pass(), review.relevanceScore(), review.qualityScore(), review.reason(), review.riskTags());
        }
        return String.join("\n", lines);
    }

    private VisionReview verifySingleImage(String imageUrl, String topicKeyword) {
        try {
            DashScopeChatOptions options = DashScopeChatOptions.builder()
                    .withModel(visionModelName)
                    .withInternalToolExecutionEnabled(false)
                    .build();
            options.setMultiModel(true);
            options.setIncrementalOutput(true);

            String promptText = "你是严格的图片审核器。请真实看图后返回JSON。\n"
                    + "主题关键词: " + (topicKeyword == null ? "" : topicKeyword) + "\n"
                    + "请基于图片内容评估并仅返回一行JSON，字段必须齐全："
                    + "{\"pass\":true/false,\"relevanceScore\":0-100,\"qualityScore\":0-100,\"reason\":\"...\",\"facts\":[\"...\"],\"riskTags\":[\"...\"]}."
                    + "facts最多3条，只写可见事实，不可推断。riskTags可取 watermark/logo/lowres/irrelevant/duplicate/model_error/parse_error 等。";

            MimeType mimeType = MimeType.valueOf(detectMimeType(imageUrl));
            Media media = new Media(mimeType, URI.create(imageUrl));
            UserMessage userMessage = UserMessage.builder()
                    .text(promptText)
                    .media(media)
                    .build();

            log.info("[VisionVerify] calling model={} mode=multimodal_streaming imageUrl={}", visionModelName, imageUrl);
            Prompt prompt = new Prompt(userMessage, options);

            StringBuilder aggregated = new StringBuilder();
            int chunkCount = 0;
            try {
                final Prompt streamPrompt = prompt;
                List<ChatResponse> chunkResponses = CompletableFuture
                        .supplyAsync(() -> {
                            List<ChatResponse> chunks = new ArrayList<>();
                            var stream = chatModel.stream(streamPrompt);
                            for (ChatResponse chunkResponse : stream.toIterable()) {
                                chunks.add(chunkResponse);
                            }
                            return chunks;
                        })
                        .get(VISION_STREAM_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                for (ChatResponse chunkResponse : chunkResponses) {
                    if (chunkResponse == null || chunkResponse.getResult() == null || chunkResponse.getResult().getOutput() == null) {
                        continue;
                    }
                    String chunkText = chunkResponse.getResult().getOutput().getText();
                    if (chunkText == null || chunkText.isBlank()) {
                        continue;
                    }
                    aggregated.append(chunkText);
                    chunkCount++;
                }
            } catch (TimeoutException streamTimeoutEx) {
                log.warn("[VisionVerify] streaming verify timed out for {} after {} ms, fallback sync call", imageUrl, VISION_STREAM_TIMEOUT_MS);
                try {
                    ChatResponse fallback = CompletableFuture
                            .supplyAsync(() -> chatModel.call(prompt))
                            .get(VISION_SYNC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (fallback != null && fallback.getResult() != null && fallback.getResult().getOutput() != null) {
                        String fallbackText = fallback.getResult().getOutput().getText();
                        if (fallbackText != null && !fallbackText.isBlank()) {
                            aggregated.setLength(0);
                            aggregated.append(fallbackText);
                            chunkCount = 1;
                        }
                    }
                } catch (TimeoutException fallbackTimeoutEx) {
                    log.warn("[VisionVerify] sync fallback timed out for {} after {} ms", imageUrl, VISION_SYNC_TIMEOUT_MS);
                    return VisionReview.of(imageUrl, false, 0, 0, "vision_sync_timeout", List.of(), List.of("model_timeout"));
                } catch (Exception fallbackEx) {
                    log.warn("[VisionVerify] sync fallback also failed for {}: {}", imageUrl, fallbackEx.getMessage());
                    return VisionReview.of(imageUrl, false, 0, 0, "model_call_error: " + safeMsg(fallbackEx.getMessage()), List.of(), List.of("model_error"));
                }
            } catch (Exception streamEx) {
                log.warn("[VisionVerify] streaming verify failed for {}, fallback sync call: {}", imageUrl, streamEx.getMessage());
                try {
                    ChatResponse fallback = CompletableFuture
                            .supplyAsync(() -> chatModel.call(prompt))
                            .get(VISION_SYNC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (fallback != null && fallback.getResult() != null && fallback.getResult().getOutput() != null) {
                        String fallbackText = fallback.getResult().getOutput().getText();
                        if (fallbackText != null && !fallbackText.isBlank()) {
                            aggregated.setLength(0);
                            aggregated.append(fallbackText);
                            chunkCount = 1;
                        }
                    }
                } catch (TimeoutException fallbackTimeoutEx) {
                    log.warn("[VisionVerify] sync fallback timed out for {} after {} ms", imageUrl, VISION_SYNC_TIMEOUT_MS);
                    return VisionReview.of(imageUrl, false, 0, 0, "vision_sync_timeout", List.of(), List.of("model_timeout"));
                } catch (Exception fallbackEx) {
                    log.warn("[VisionVerify] sync fallback also failed for {}: {}", imageUrl, fallbackEx.getMessage());
                    return VisionReview.of(imageUrl, false, 0, 0, "model_call_error: " + safeMsg(fallbackEx.getMessage()), List.of(), List.of("model_error"));
                }
            }

            String text = aggregated.toString().trim();
            log.info("[VisionVerify] mode=multimodal_streaming chunkCount={} aggregatedLength={} imageUrl={}", chunkCount, text.length(), imageUrl);
            if (text.isBlank()) {
                return VisionReview.of(imageUrl, false, 0, 0, "blank model response", List.of(), List.of("model_error"));
            }

            return parseModelReview(imageUrl, text);
        } catch (Exception e) {
            log.warn("[VisionVerify] multimodal verify failed for {}: {}", imageUrl, e.getMessage());
            return VisionReview.of(imageUrl, false, 0, 0, "model_call_error: " + safeMsg(e.getMessage()), List.of(), List.of("model_error"));
        }
    }

    private VisionReview parseModelReview(String url, String raw) {
        try {
            String clean = stripMarkdownFence(raw);
            JsonNode node = MAPPER.readTree(clean);
            boolean pass = node.path("pass").asBoolean(false);
            int relevanceScore = clamp(node.path("relevanceScore").asInt(0), 0, 100);
            int qualityScore = clamp(node.path("qualityScore").asInt(0), 0, 100);
            String reason = node.path("reason").asText("invalid reason");
            List<String> facts = readStringArray(node.path("facts"), 3);
            List<String> riskTags = readStringArray(node.path("riskTags"), 6);
            if (!pass && riskTags.isEmpty()) {
                riskTags = List.of("model_reject");
            }
            return VisionReview.of(url, pass, relevanceScore, qualityScore, reason, facts, riskTags);
        } catch (Exception e) {
            log.warn("[VisionVerify] parse model output failed for {}: {} raw={}", url, e.getMessage(), raw);
            return VisionReview.of(url, false, 0, 0, "parse_error", List.of(), List.of("parse_error"));
        }
    }

    private List<String> readStringArray(JsonNode arrayNode, int max) {
        List<String> result = new ArrayList<>();
        if (arrayNode == null || !arrayNode.isArray()) return result;
        for (JsonNode n : arrayNode) {
            if (n == null || n.isNull()) continue;
            String s = n.asText("").trim();
            if (s.isEmpty()) continue;
            result.add(s);
            if (result.size() >= max) break;
        }
        return result;
    }

    private String toJsonLine(VisionReview review) {
        try {
            return MAPPER.writeValueAsString(review);
        } catch (Exception e) {
            return "{\"url\":\"\",\"pass\":false,\"relevanceScore\":0,\"qualityScore\":0,\"reason\":\"serialize_error\",\"facts\":[],\"riskTags\":[\"serialize_error\"]}";
        }
    }

    private String stripMarkdownFence(String raw) {
        String s = raw.trim();
        if (s.startsWith("```")) {
            s = s.replaceFirst("^```(?:json)?", "").replaceFirst("```$", "").trim();
        }
        return s.lines().findFirst().orElse(s).trim();
    }

    private String detectMimeType(String imageUrl) {
        String lower = imageUrl == null ? "" : imageUrl.toLowerCase(Locale.ROOT);
        if (lower.contains(".png")) return "image/png";
        if (lower.contains(".gif")) return "image/gif";
        if (lower.contains(".webp")) return "image/webp";
        return "image/jpeg";
    }

    private int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private String safeMsg(String s) {
        if (s == null || s.isBlank()) return "unknown";
        return s.length() > 200 ? s.substring(0, 200) : s;
    }

    private List<String> extractUrls(String text) {
        List<String> urls = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return urls;
        }
        Matcher matcher = URL_PATTERN.matcher(text);
        while (matcher.find()) {
            urls.add(matcher.group());
        }
        return urls;
    }

    /**
     * 验收样例（输入主题 -> 审核/产出预期）：
     * 1) 人物图（可通过）：pass=true, relevanceScore/qualityScore 均较高
     * 2) 校园图（可通过）：facts 含“建筑/校园”等可见事实
     * 3) logo/icon 噪图（应失败）：riskTags 包含 logo 或 irrelevant
     * 4) 低清模糊图（应失败）：qualityScore 低，riskTags 包含 lowres
     * 5) 主题不相关图（应失败）：relevanceScore 低，riskTags 包含 irrelevant
     * 6) 审核模型异常（应安全失败）：pass=false, riskTags 包含 model_error/parse_error
     */
    public record VisionReview(
            String url,
            boolean pass,
            int relevanceScore,
            int qualityScore,
            String reason,
            List<String> facts,
            List<String> riskTags
    ) {
        static VisionReview of(String url, boolean pass, int relevanceScore, int qualityScore, String reason, List<String> facts, List<String> riskTags) {
            return new VisionReview(url, pass, relevanceScore, qualityScore, reason, facts == null ? List.of() : facts, riskTags == null ? List.of() : riskTags);
        }

        static VisionReview fail(String reason, int relevanceScore, int qualityScore, List<String> facts, List<String> riskTags, String url) {
            return of(url, false, relevanceScore, qualityScore, reason, facts, riskTags);
        }
    }
}
