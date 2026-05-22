package com.lin.aiagent.service;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 统一文本规范化：清理非代码块中的标题语法与噪声字符。
 * 规则采用分层流水线：结构层 -> 噪声层 -> 终态层，避免 n/# 互相触发回归。
 */
@Service
public class TextNormalizeService {

    private static final Pattern CODE_BLOCK_PATTERN = Pattern.compile("```[\\s\\S]*?```");

    public String normalizeForFinal(String raw) {
        return normalize(raw, true);
    }

    public String normalizeForStreaming(String raw) {
        return normalize(raw, false);
    }

    private String normalize(String raw, boolean fullMode) {
        if (raw == null || raw.isBlank()) return raw == null ? "" : raw;
        SegmentResult sr = protectCodeBlocks(raw);
        String normalized = normalizePlainText(sr.textWithoutCodeBlocks, fullMode);
        return restoreCodeBlocks(normalized, sr.codeBlocks);
    }

    private String normalizePlainText(String text, boolean fullMode) {
        if (text == null || text.isBlank()) return text == null ? "" : text;

        String s = normalizeHeadingCanonical(normalizeNoiseLayer(normalizeStructureLayer(text)));

        if (!fullMode) {
            return s.replaceAll("\\n{3,}", "\\n\\n").trim();
        }

        s = reflowParagraphs(s);
        return sanitizeFinalText(s).trim();
    }

    private String normalizeStructureLayer(String text) {
        return text
                .replace("\r\n", "\n")
                .replaceAll("([\\p{IsHan}A-Za-z0-9，。；：！？,.!?）】》”’])\\s*(#{1,6}\\s*)(?=\\s*\\S)", "$1\\n$2")
                .replaceAll("([^\\n])\\s*(【\\s*#{1,6}\\s*)", "$1\\n$2")
                .replaceAll("(?m)(^\\s*#{1,6}[^\\n]*)(#{1,6}\\s*)", "$1\\n$2")
                .replaceAll("(?m)^\\s*【\\s*#{1,6}\\s*(.+?)\\s*】\\s*$", "【$1】")
                .replaceAll("(?m)^\\s*#{1,6}\\s*(.+?)\\s*$", "【$1】");
    }

    private String normalizeNoiseLayer(String text) {
        return text
                .replaceAll("(?m)(^|[\\s，。；：！？,.!?()（）【】\\[\\]{}<>“”‘’\"'])n{1,}\\s*(#{1,6}\\s*)", "$1$2")
                .replaceAll("(?m)【\\s*n{1,}\\s*(#{1,6}\\s*)", "【$1")
                .replaceAll("([\\p{IsHan}])n{2,}([\\p{IsHan}A-Za-z0-9])", "$1 $2")
                .replaceAll("([。！？；：）】》”’.,!?;:)\\]}>])\\s*n{2,}(?=\\S)", "$1 ")
                .replaceAll("([\\p{IsHan}])n{1,2}(?=$|[\\s，。；：！？,.!?()（）【】\\[\\]{}<>“”‘’\"'])", "$1")
                .replaceAll("([。！？；：）】》”’.,!?;:)\\]}>])\\s*n{1,}(?=\\s|$)", "$1")
                .replaceAll("(^|[\\s，。；：！？,.!?()（）【】\\[\\]{}<>“”‘’\"'])n{1,}(?=$|[\\s，。；：！？,.!?()（）【】\\[\\]{}<>“”‘’\"'])", "$1")
                .replaceAll("\\n{3,}", "\\n\\n");
    }

    private String normalizeHeadingCanonical(String text) {
        return text
                .replaceAll("(?m)^\\s*【\\s*#{1,6}\\s*(.+?)\\s*】\\s*$", "【$1】")
                .replaceAll("(?m)^\\s*#{1,6}\\s*(.+?)\\s*$", "【$1】");
    }

    private String sanitizeFinalText(String text) {
        if (text == null || text.isBlank()) return text == null ? "" : text;
        return text
                .replaceAll("(?is)VerifiedImageMeta\\(JSON\\):\\s*\\[[\\s\\S]*]\\s*$", "")
                .replaceAll("(?i)image-(\\d+)\\s*(?=▲\\s*图\\s*\\1)", "")
                .replaceAll("(?i)nnimage-(\\d+)\\s*", "")
                .replaceAll("(?mi)^\\s*\\*?\\s*▲\\s*图\\s*\\d+\\s*[：:].*\\*?\\s*$", "")
                .replaceAll("(?mi)^\\s*\\*?\\s*图\\s*\\d+\\s*[：:].*\\*?\\s*$", "")
                .replaceAll("(?mi)^\\s*\\*[^\\n]*图\\s*\\d+[^\\n]*\\*\\s*$", "")
                .replaceAll("\\n{3,}", "\\n\\n")
                .trim();
    }

    private String reflowParagraphs(String text) {
        String[] lines = text.split("\\n", -1);
        StringBuilder out = new StringBuilder();
        StringBuilder paragraph = new StringBuilder();

        for (String rawLine : lines) {
            String line = rawLine == null ? "" : rawLine.trim();

            if (line.isEmpty()) {
                flushParagraph(out, paragraph);
                continue;
            }

            if (isHeadingLine(line)) {
                flushParagraph(out, paragraph);
                appendBlock(out, line);
                continue;
            }

            if (isStructuralLine(line)) {
                flushParagraph(out, paragraph);
                appendLine(out, line);
                continue;
            }

            if (!paragraph.isEmpty()) paragraph.append(' ');
            paragraph.append(line);
        }

        flushParagraph(out, paragraph);

        return out.toString()
                .replaceAll("[ \\t]+", " ")
                .replaceAll("\\n{3,}", "\\n\\n")
                .trim();
    }

    private boolean isHeadingLine(String line) {
        return line.matches("^【.+】$");
    }

    private boolean isStructuralLine(String line) {
        return line.matches("^(?:-|\\*|\\d+\\.)\\s+.+")
                || line.matches("^>\\s*.+")
                || line.matches("^\\|.*\\|$");
    }

    private void flushParagraph(StringBuilder out, StringBuilder paragraph) {
        if (paragraph.isEmpty()) return;
        appendBlock(out, paragraph.toString());
        paragraph.setLength(0);
    }

    private void appendBlock(StringBuilder out, String block) {
        if (out.length() > 0 && !out.toString().endsWith("\n\n")) {
            out.append("\n\n");
        }
        out.append(block.trim());
    }

    private void appendLine(StringBuilder out, String line) {
        if (out.length() > 0 && !out.toString().endsWith("\n")) {
            out.append("\n");
        }
        out.append(line.trim()).append("\n");
    }

    private SegmentResult protectCodeBlocks(String raw) {
        List<String> codeBlocks = new ArrayList<>();
        Matcher m = CODE_BLOCK_PATTERN.matcher(raw);
        StringBuffer sb = new StringBuffer();
        int idx = 0;
        while (m.find()) {
            codeBlocks.add(m.group());
            String token = "@@CODE_BLOCK_" + idx + "@@";
            m.appendReplacement(sb, Matcher.quoteReplacement(token));
            idx++;
        }
        m.appendTail(sb);
        return new SegmentResult(sb.toString(), codeBlocks);
    }

    private String restoreCodeBlocks(String text, List<String> codeBlocks) {
        String restored = text;
        for (int i = 0; i < codeBlocks.size(); i++) {
            restored = restored.replace("@@CODE_BLOCK_" + i + "@@", codeBlocks.get(i));
        }
        return restored;
    }

    private record SegmentResult(String textWithoutCodeBlocks, List<String> codeBlocks) {
    }
}
