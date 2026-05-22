package com.lin.aiagent.orchestration.composer;

import com.lin.aiagent.orchestration.context.TaskContext;
import com.lin.aiagent.orchestration.model.TaskType;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

@Component
public class ResponseComposer {

    /** 搜图场景与配图穿插时，超过此长度的「检索摘要」视为易含杂质，改走短文案+链接 */
    private static final int MAX_IMAGE_SEARCH_SUMMARY_CHARS = 1_800;

    public String compose(TaskContext context) {
        if (isImageTask(context.getTaskType())) {
            String result = composeImageAnswer(context);
            context.setFinalAnswer(result);
            return result;
        }

        if (context.getTaskType() == TaskType.PDF_REPORT_WITH_IMAGES) {
            String result = composePdfReportWithImages(context);
            context.setFinalAnswer(result);
            return result;
        }

        if (isResearchTask(context.getTaskType())) {
            String result = composeResearchAnswer(context);
            context.setFinalAnswer(result);
            return result;
        }

        if (context.getFinalAnswer() != null && !context.getFinalAnswer().isBlank()) {
            return context.getFinalAnswer();
        }
        if (context.getResearchSummary() != null && !context.getResearchSummary().isBlank()) {
            context.setFinalAnswer(context.getResearchSummary());
            return context.getResearchSummary();
        }
        String fallback = context.getUserQuery() == null ? "未产出结果。" : context.getUserQuery();
        context.setFinalAnswer(fallback);
        return fallback;
    }

    private boolean isImageTask(TaskType taskType) {
        return taskType == TaskType.IMAGE_SEARCH
                || taskType == TaskType.IMAGE_VERIFY
                || taskType == TaskType.MULTIMODAL_VERIFY;
    }

    private boolean isResearchTask(TaskType taskType) {
        return taskType == TaskType.SEARCH
                || taskType == TaskType.NEWS
                || taskType == TaskType.MAP
                || taskType == TaskType.PDF_REPORT
                || taskType == TaskType.PDF_REPORT_WITH_IMAGES;
    }

    /** 带图报告：正文与配图穿插 */
    private String composePdfReportWithImages(TaskContext context) {
        String summary = context.getResearchSummary();
        if (summary == null || summary.isBlank()) {
            return "当前检索流程未产出可靠结果，请稍后重试。";
        }
        String head = "以下为根据网络检索整理的研究型内容，含正文与可核对来源：\n\n";
        List<String> verifiedUrls = context.getVerifiedImageUrls();
        if (verifiedUrls == null || verifiedUrls.isEmpty()) {
            StringBuilder sb = new StringBuilder(head).append(summary);
            appendTopSourceLinks(sb, context, 5);
            return sb.toString().trim();
        }
        StringBuilder sb = new StringBuilder(head);
        String[] paragraphs = summary.split("\n\n+");
        int imgIndex = 0;
        int insertEvery = Math.max(1, (int) Math.ceil((double) paragraphs.length / verifiedUrls.size()));
        for (int i = 0; i < paragraphs.length; i++) {
            String para = paragraphs[i].trim();
            if (!para.isBlank()) {
                sb.append(para).append("\n\n");
            }
            if ((i + 1) % insertEvery == 0 && imgIndex < verifiedUrls.size()) {
                String url = verifiedUrls.get(imgIndex++);
                sb.append("![ ](").append(url).append(")\n\n");
            }
        }
        while (imgIndex < verifiedUrls.size()) {
            sb.append("![ ](").append(verifiedUrls.get(imgIndex++)).append(")\n\n");
        }
        appendTopSourceLinks(sb, context, 5);
        return sb.toString().trim();
    }

    private String composeImageAnswer(TaskContext context) {
        if (!context.getVerifiedImageUrls().isEmpty()) {
            if (shouldReturnUrlsOnly(context)) {
                return String.join("\n", context.getVerifiedImageUrls());
            }
            return buildVerifiedImageAnswer(context);
        }
        if (!context.getImageUrls().isEmpty()) {
            if (context.getTaskType() == TaskType.MULTIMODAL_VERIFY) {
                return "图片核验已完成，但当前未发现可确认通过的图片，请结合外部证据谨慎判断。";
            }
            return "图片检索已完成，但当前没有通过核验的结果，请更换关键词后重试。";
        }
        if (context.getTaskType() == TaskType.MULTIMODAL_VERIFY && context.getResearchSummary() != null && !context.getResearchSummary().isBlank()) {
            return "图片核验未产出有效结果，以下是补充检索信息：\n\n" + context.getResearchSummary();
        }
        return "当前图片流程未产出可用结果，请稍后重试。";
    }

    private String composeResearchAnswer(TaskContext context) {
        String summary = context.getResearchSummary();
        if (summary == null || summary.isBlank()) {
            return "当前检索流程未产出可靠结果，请稍后重试。";
        }
        return switch (context.getTaskType()) {
            case NEWS -> "以下为中国新闻与资讯整理（来源见正文或文尾链接）：\n\n" + summary;
            case MAP -> "以下是地点/场所相关检索结果：\n\n" + summary;
            case SEARCH -> "以下为信息检索与归纳（正文已用中文为主整理）：\n\n" + summary;
            case PDF_REPORT -> "以下为研究型/报告类长文（已在对话中结构化呈现，便于阅读与参考）：\n\n" + summary;
            default -> summary;
        };
    }

    private boolean shouldReturnUrlsOnly(TaskContext context) {
        String query = context.getUserQuery() == null ? "" : context.getUserQuery().toLowerCase();
        return query.contains("only return url")
                || query.contains("only return urls")
                || query.contains("只返回url")
                || query.contains("只返回链接")
                || query.contains("仅返回url");
    }

    private String buildVerifiedImageAnswer(TaskContext context) {
        StringBuilder sb = new StringBuilder();
        if (context.getTaskType() == TaskType.IMAGE_VERIFY) {
            sb.append("图片核验已完成，以下为通过核验的图片：\n\n");
            for (String url : context.getVerifiedImageUrls()) {
                sb.append("![ ](").append(url).append(")\n\n");
            }
            if (context.getResearchSummary() != null && !context.getResearchSummary().isBlank()) {
                sb.append("补充证据：\n").append(context.getResearchSummary());
            }
            return sb.toString().trim();
        }
        // IMAGE_SEARCH：将图片分散插入文字段落之间（摘要须干净、简短，避免图库站整页 HTML 进答案）
        String summary = context.getResearchSummary();
        boolean hasUsableSummary = summary != null && !summary.isBlank()
                && !summary.startsWith("Error") && !summary.startsWith("No results");
        if (context.getTaskType() == TaskType.IMAGE_SEARCH) {
            hasUsableSummary = hasUsableSummary && isCleanImageSearchCompanionText(summary);
        }

        if (!hasUsableSummary) {
            sb.append("图片搜索与核验已完成，以下为可用图片：\n\n");
            for (String url : context.getVerifiedImageUrls()) {
                sb.append("![ ](").append(url).append(")\n\n");
            }
            appendTopSourceLinks(sb, context, 5);
            return sb.toString().trim();
        }

        if (context.getTaskType() == TaskType.IMAGE_SEARCH && summary.length() > MAX_IMAGE_SEARCH_SUMMARY_CHARS) {
            summary = summary.substring(0, MAX_IMAGE_SEARCH_SUMMARY_CHARS).trim() + "…";
        }

        // 将文字按段落拆分，图片均匀插入段落间
        List<String> verifiedUrls = context.getVerifiedImageUrls();
        String[] paragraphs = summary.split("\n\n+");
        int imgIndex = 0;
        int insertEvery = verifiedUrls.isEmpty() ? Integer.MAX_VALUE
                : Math.max(1, (int) Math.ceil((double) paragraphs.length / verifiedUrls.size()));

        for (int i = 0; i < paragraphs.length; i++) {
            String para = paragraphs[i].trim();
            if (!para.isBlank()) {
                sb.append(para).append("\n\n");
            }
            // 每隔 insertEvery 段后插入一张图片
            if ((i + 1) % insertEvery == 0 && imgIndex < verifiedUrls.size()) {
                String url = verifiedUrls.get(imgIndex++);
                sb.append("![ ](").append(url).append(")\n\n");
            }
        }
        // 剩余未插入的图片追加到末尾
        while (imgIndex < verifiedUrls.size()) {
            String url = verifiedUrls.get(imgIndex++);
            sb.append("![ ](").append(url).append(")\n\n");
        }
        if (context.getTaskType() == TaskType.IMAGE_SEARCH) {
            appendTopSourceLinks(sb, context, 5);
        }
        return sb.toString().trim();
    }

    private static boolean isCleanImageSearchCompanionText(String summary) {
        if (summary.length() > MAX_IMAGE_SEARCH_SUMMARY_CHARS) {
            return false;
        }
        String low = summary.toLowerCase(Locale.ROOT);
        if (low.contains("cookie policy") || low.contains("strictly necessary") || low.contains("accept all")
                || low.contains("privacy preference") || low.contains("manage consent")
                || low.contains("performance cookies") || summary.contains("Cookie Policy")) {
            return false;
        }
        if ((low.contains("pexels") || low.contains("freepik") || low.contains("getty images"))
                && (low.contains("subscribe") || low.contains("user id:") || low.contains("timestamp:"))) {
            return false;
        }
        if (summary.contains("Quick answer:") || summary.contains("标题:") && summary.lines().count() > 12) {
            return false;
        }
        return true;
    }

    private static void appendTopSourceLinks(StringBuilder sb, TaskContext context, int max) {
        List<String> urls = context.getSourceUrls();
        if (urls == null || urls.isEmpty()) {
            return;
        }
        sb.append("\n**参考来源（网页检索，可点开核对）**\n\n");
        int n = 0;
        for (String u : urls) {
            if (u == null || u.isBlank()) continue;
            sb.append("- ").append(u).append('\n');
            if (++n >= max) break;
        }
    }
}
