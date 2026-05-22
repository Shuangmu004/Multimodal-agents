package com.lin.aiagent.integration.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lin.aiagent.service.OssService;
import com.lin.aiagent.service.RetrievalEnhancerService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 图片搜索工具（基于 Tavily API）
 */
@Slf4j
public class ImageSearchTool {

    private static final int TIMEOUT_MS = 8000;
    private static final int CONNECT_TIMEOUT_MS = 3000;
    private static final int READ_TIMEOUT_MS = 5000;
    private static final int MAX_IMAGE_BYTES = 30 * 1024 * 1024;
    private static final int MAX_UPLOAD_CANDIDATES = 3;
    private static final int MIN_IMAGE_BYTES = 1024;
    private static final int MIN_DIM = 50;
    private static final int MAX_DIM = 12000;
    private static final int MAX_CANDIDATES = 3;
    private static final int MAX_FINAL_IMAGES = 2;
    private static final int MAX_QUERY_VARIANTS = 2;
    private static final long SEARCH_BUDGET_MS = 22000L;
    private static final int LOW_SPEED_MIN_BYTES = 32 * 1024;
    private static final long LOW_SPEED_WINDOW_MS = 8000L;
    private static final List<String> SUPPORTED_EXT = Arrays.asList(".jpg", ".jpeg", ".png", ".gif", ".webp");
    private static final List<String> ALLOWED_CONTENT_TYPES = Arrays.asList("image/jpeg", "image/png", "image/webp", "image/gif");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 低质量图片域名/路径关键词黑名单（logo、头像、icon 等） */
    private static final List<String> NOISE_KEYWORDS = Arrays.asList(
            "logo", "favicon", "avatar", "icon", "badge", "sprite",
            "banner_ad", "ad_", "_ad.", "pixel", "tracking",
            "1x1", "placeholder", "blank", "spacer", "thumbnail/16",
            "thumbnail/32", "thumbnail/48", "s=16", "s=32", "s=48"
    );

    /** 判断 URL 是否为低质量噪图 */
    private static boolean isNoisyImage(String url) {
        if (url == null || url.isBlank()) return true;
        String lower = url.toLowerCase();
        for (String kw : NOISE_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    private final RestClient restClient;
    private final String apiKey;
    private final OssService ossService;
    private final RetrievalEnhancerService retrievalEnhancerService;

    public ImageSearchTool(String apiKey,
                           OssService ossService,
                           RetrievalEnhancerService retrievalEnhancerService) {
        this.apiKey = apiKey;
        this.ossService = ossService;
        this.retrievalEnhancerService = retrievalEnhancerService;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(TIMEOUT_MS);
        requestFactory.setReadTimeout(TIMEOUT_MS);
        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }

    @Tool(description = "Search for images using Tavily. " +
            "ONLY call this tool when the user explicitly requests images, pictures, or visual content. " +
            "Returns a list of OSS image URLs for later verification.")
    public String searchImages(
            @ToolParam(description = "Image search query keyword") String query) {
        long deadline = System.currentTimeMillis() + SEARCH_BUDGET_MS;
        try {
            List<String> queryVariants = buildStrongSafeQueryVariants(query);
            String lastFailure = "No images found for query: " + query;
            for (String actualQuery : queryVariants) {
                if (System.currentTimeMillis() >= deadline) {
                    return "Error searching images: timeout budget exceeded";
                }
                String result = searchImagesWithQuery(query, actualQuery, deadline);
                if (!result.startsWith("No ") && !result.startsWith("Error searching images:")) {
                    return result;
                }
                lastFailure = result;
                if (result.startsWith("Error searching images:")) {
                    break;
                }
            }
            return lastFailure;
        } catch (Exception e) {
            return "Error searching images: " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private List<String> buildStrongSafeQueryVariants(String query) {
        LinkedHashSet<String> variants = new LinkedHashSet<>();
        String normalized = query == null ? "" : query.replaceAll("\\s+", " ").trim();
        if (!normalized.isBlank()) {
            variants.add(normalized);
        }

        try {
            List<String> enhancerVariants = retrievalEnhancerService.buildQueryVariants(normalized);
            for (String variant : enhancerVariants) {
                String cleaned = sanitizeVariant(variant);
                if (!cleaned.isBlank()) {
                    variants.add(cleaned);
                }
                if (variants.size() >= MAX_QUERY_VARIANTS) {
                    break;
                }
            }
        } catch (Exception ignored) {
        }

        if (variants.size() < MAX_QUERY_VARIANTS) {
            String hardened = buildPhotoIntentVariant(normalized);
            if (!hardened.isBlank()) {
                variants.add(hardened);
            }
        }

        List<String> result = new ArrayList<>(variants);
        if (result.size() > MAX_QUERY_VARIANTS) {
            return result.subList(0, MAX_QUERY_VARIANTS);
        }
        return result;
    }

    private String sanitizeVariant(String variant) {
        if (variant == null) {
            return "";
        }
        return variant.replaceAll("\\s+", " ").trim();
    }

    private String buildPhotoIntentVariant(String query) {
        String normalized = sanitizeVariant(query);
        if (normalized.isBlank()) {
            return "";
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        if (lower.contains("photo") || lower.contains("image") || lower.contains("hd") || lower.contains("高清") || lower.contains("图片")) {
            return normalized;
        }
        if (lower.matches("^[a-z0-9 _-]{1,24}$")) {
            return normalized + " photo hd";
        }
        return normalized + " 高清图片";
    }

    private String searchImagesWithQuery(String originalQuery, String actualQuery, long deadlineMs) {
        if (System.currentTimeMillis() >= deadlineMs) {
            return "Error searching images: timeout budget exceeded";
        }
        String alreadyUsedUrls = "";
        JsonNode response = restClient.post()
                .uri("https://api.tavily.com/search")
                .header("Content-Type", "application/json")
                .body(Map.of(
                        "api_key", apiKey,
                        "query", actualQuery,
                        "search_depth", "basic",
                        "topic", "general",
                        "max_results", MAX_CANDIDATES,
                        "include_images", true
                ))
                .retrieve()
                .body(JsonNode.class);

        if (response == null) return "No images found for query: " + originalQuery;

        List<String> candidates = new ArrayList<>();
        JsonNode images = response.path("images");
        if (images.isArray()) {
            for (JsonNode imageNode : images) {
                String bestUrl = imageNode.asText("");
                if (bestUrl.isBlank()) continue;
                String lower = bestUrl.toLowerCase().split("\\?")[0];
                boolean supported = SUPPORTED_EXT.stream().anyMatch(lower::endsWith)
                        || lower.contains(".jpg") || lower.contains(".png") || lower.contains(".webp") || lower.contains(".gif");
                if ((supported || bestUrl.startsWith("http")) && !isNoisyImage(bestUrl)) {
                    candidates.add(bestUrl);
                }
                if (candidates.size() >= MAX_CANDIDATES) break;
            }
        }

        String uploadResult = uploadSearchCandidates(originalQuery, candidates, deadlineMs);
        if (!uploadResult.startsWith("No ") && !uploadResult.startsWith("Error searching images:")) {
            return uploadResult;
        }
        return uploadResult;
    }

    private String uploadSearchCandidates(String originalQuery, List<String> candidates, long deadlineMs) {
        int candidateCount = candidates.size();
        log.info("[ImageSearchTool] query='{}' candidateCount={} deadlineRemainingMs={}",
                originalQuery, candidateCount, Math.max(0, deadlineMs - System.currentTimeMillis()));
        if (candidateCount == 0) {
            log.info("[ImageSearchTool] candidateCount=0, technicalFail=0, ossSuccess=0");
            return "No candidate images found after filtering for query: " + originalQuery;
        }

        log.info("[ImageSearchTool] uploadConfig maxCandidates={} budgetMs={}", MAX_UPLOAD_CANDIDATES, SEARCH_BUDGET_MS);

        List<String> ossLines = new ArrayList<>();
        List<UploadedImageMeta> uploadedMetas = new ArrayList<>();
        int ossSuccessCount = 0;
        int technicalFail = 0;
        int idx = 1;
        for (String sourceUrl : candidates) {
            if (System.currentTimeMillis() >= deadlineMs) {
                log.warn("[ImageSearchTool] timeout budget exceeded during upload stage, stop remaining items");
                break;
            }
            if (ossSuccessCount >= MAX_FINAL_IMAGES) {
                break;
            }
            DownloadValidationResult vr = validateDownloadedImage(sourceUrl);
            if (!vr.ok()) {
                technicalFail++;
                log.info("[ImagePipeline] sourceUrl={} failReason={} httpStatus={} contentType={} bytes={} width={} height={}",
                        sourceUrl, vr.failReason(), vr.httpStatus(), safe(vr.contentType()), vr.bytes(), vr.width(), vr.height());
                continue;
            }
            try {
                String ossUrl = ossService.uploadBytes(vr.data(), vr.suffix(), vr.contentType());
                String imageId = "image-" + idx;
                String caption = buildSafeCaption(originalQuery);
                ossLines.add("title: " + imageId + ", url: " + ossUrl + ", caption: " + caption);
                uploadedMetas.add(new UploadedImageMeta(imageId, ossUrl, sourceUrl, caption));
                ossSuccessCount++;
                idx++;
                log.info("[ImagePipeline] sourceUrl={} ossUrl={} failReason=- httpStatus={} contentType={} bytes={} width={} height={}",
                        sourceUrl, ossUrl, vr.httpStatus(), vr.contentType(), vr.bytes(), vr.width(), vr.height());
            } catch (Exception ex) {
                technicalFail++;
                log.warn("[ImagePipeline] sourceUrl={} failReason=oss-upload-fail httpStatus={} contentType={} bytes={} width={} height={} err={}",
                        sourceUrl, vr.httpStatus(), safe(vr.contentType()), vr.bytes(), vr.width(), vr.height(), ex.getMessage());
            }
        }

        int finalShownCount = ossSuccessCount;
        log.info("[ImageSearchTool] candidateCount={} technicalFail={} ossSuccessCount={} finalShownCount={}",
                candidateCount, technicalFail, ossSuccessCount, finalShownCount);

        if (ossSuccessCount == 0) {
            return "No valid image uploaded. technicalFail=" + technicalFail;
        }

        String legacyOutput = "Found OSS images:\n" + String.join("\n", ossLines);
        return legacyOutput + "\n\nUploadedImageMeta(JSON):\n" + toJsonSafe(uploadedMetas);
    }

    private DownloadValidationResult validateDownloadedImage(String sourceUrl) {
        HttpURLConnection conn = null;
        int httpStatus = -1;
        String contentType = "";
        try {
            conn = (HttpURLConnection) new URL(sourceUrl).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            conn.setInstanceFollowRedirects(true);

            httpStatus = conn.getResponseCode();
            if (httpStatus < 200 || httpStatus >= 300) {
                return DownloadValidationResult.fail("http-error", httpStatus, contentType, 0, -1, -1);
            }

            contentType = normalizeContentType(conn.getContentType());
            if (!ALLOWED_CONTENT_TYPES.contains(contentType)) {
                return DownloadValidationResult.fail("non-image", httpStatus, contentType, 0, -1, -1);
            }

            try (InputStream in = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                long startTs = System.currentTimeMillis();
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    if (out.size() > MAX_IMAGE_BYTES) {
                        return DownloadValidationResult.fail("oversize", httpStatus, contentType, out.size(), -1, -1);
                    }
                    if (System.currentTimeMillis() - startTs > LOW_SPEED_WINDOW_MS && out.size() < LOW_SPEED_MIN_BYTES) {
                        return DownloadValidationResult.fail("slow-connection", httpStatus, contentType, out.size(), -1, -1);
                    }
                }
                byte[] data = out.toByteArray();
                if (data.length < MIN_IMAGE_BYTES) {
                    return DownloadValidationResult.fail("too-small", httpStatus, contentType, data.length, -1, -1);
                }

                ImageFormat format = detectImageFormatByMagic(data);
                if (format == null) {
                    return DownloadValidationResult.fail("invalid-magic", httpStatus, contentType, data.length, -1, -1);
                }
                if (!format.contentType().equals(contentType)) {
                    return DownloadValidationResult.fail("content-type-mismatch", httpStatus, contentType, data.length, -1, -1);
                }

                BufferedImage image = ImageIO.read(new ByteArrayInputStream(data));
                if (image == null) {
                    return DownloadValidationResult.fail("decode-fail", httpStatus, contentType, data.length, -1, -1);
                }
                int width = image.getWidth();
                int height = image.getHeight();
                if (width < MIN_DIM || height < MIN_DIM || width > MAX_DIM || height > MAX_DIM) {
                    return DownloadValidationResult.fail("invalid-dimension", httpStatus, contentType, data.length, width, height);
                }

                return DownloadValidationResult.ok(data, format.suffix(), format.contentType(), httpStatus, width, height);
            }
        } catch (Exception e) {
            return DownloadValidationResult.fail(classifyDownloadException(e), httpStatus, contentType, 0, -1, -1);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private ImageFormat detectImageFormatByMagic(byte[] data) {
        if (data == null || data.length < 12) return null;
        if ((data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF) return new ImageFormat(".jpg", "image/jpeg");
        if ((data[0] & 0xFF) == 0x89 && data[1] == 0x50 && data[2] == 0x4E && data[3] == 0x47 && data[4] == 0x0D && data[5] == 0x0A && data[6] == 0x1A && data[7] == 0x0A) return new ImageFormat(".png", "image/png");
        if (data[0] == 'G' && data[1] == 'I' && data[2] == 'F' && data[3] == '8' && (data[4] == '7' || data[4] == '9') && data[5] == 'a') return new ImageFormat(".gif", "image/gif");
        if (data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F' && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') return new ImageFormat(".webp", "image/webp");
        return null;
    }

    private String classifyDownloadException(Exception e) {
        if (e instanceof SocketTimeoutException) return "timeout";
        String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        if (msg.contains("timeout")) return "timeout";
        if (msg.contains("http")) return "http-error";
        if (msg.contains("decode")) return "decode-fail";
        if (msg.contains("large") || msg.contains("oversize")) return "oversize";
        if (msg.contains("slow")) return "slow-connection";
        return "technical-error";
    }

    private String normalizeContentType(String raw) {
        if (raw == null) return "";
        String v = raw.trim().toLowerCase(Locale.ROOT);
        int semi = v.indexOf(';');
        return semi > 0 ? v.substring(0, semi).trim() : v;
    }

    private String safe(String v) {
        return v == null || v.isBlank() ? "-" : v;
    }

    private String buildSafeCaption(String query) {
        return "与主题“" + safeTopic(query) + "”相关的图片";
    }

    private String safeTopic(String query) {
        if (!StringUtils.hasText(query)) {
            return "当前话题";
        }
        String trimmed = query.replaceAll("\\s+", " ").trim();
        return trimmed.length() > 24 ? trimmed.substring(0, 24) + "…" : trimmed;
    }

    private String toJsonSafe(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            return "[]";
        }
    }

    private record UploadedImageMeta(String id, String url, String sourceUrl, String caption) {}
    private record ImageFormat(String suffix, String contentType) {}
    private record DownloadValidationResult(boolean ok, byte[] data, String suffix, String contentType, int httpStatus, int width, int height, String failReason, int bytes) {
        static DownloadValidationResult ok(byte[] data, String suffix, String contentType, int httpStatus, int width, int height) {
            return new DownloadValidationResult(true, data, suffix, contentType, httpStatus, width, height, "", data.length);
        }

        static DownloadValidationResult fail(String failReason, int httpStatus, String contentType, int bytes, int width, int height) {
            return new DownloadValidationResult(false, null, "", contentType, httpStatus, width, height, failReason, bytes);
        }
    }

}
