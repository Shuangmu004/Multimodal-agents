package com.lin.aiagent.integration.tools;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 网页抓取工具（增强版：黑名单过滤 + 图片去重 + 页脚精准剔除 + 噪音消除）
 */
public class WebScrapingTool {

    private static final String[] BLACKLIST = {
        "(?i)mate\\s*\\d+", "(?i)\\bleica\\b", "(?i)\\bcamera\\b",
        "(?i)\\bAHA\\b", "版权所有", "©", "(?i)copyright",
        "(?i)all rights reserved", "(?i)watermark",
        "(?i)\\bP\\d{2}\\b", "(?i)nova\\s*\\d+", "(?i)\\bkirin\\b",
        "(?i)bytedance", "(?i)tiktok", "(?i)byte dance"
    };

    @Tool(description = "Scrape the content of a web page")
    public String scrapeWebPage(@ToolParam(description = "URL of the web page to scrape") String url) {
        try {
            Document document = Jsoup.connect(url)
                    .timeout(15000)
                    .userAgent("Mozilla/5.0 (compatible; LinAgent/1.0)")
                    .get();

            // 移除干扰性标签（含页脚、版权区域精准选择器）
            document.select(
                "script, style, iframe, noscript, svg, canvas, "
                + "footer, nav, aside, header, form, button, input, "
                + ".footer, #footer, .copyright, #copyright, "
                + ".site-footer, .page-footer, .bottom-bar, "
                + "[class*='ad'], [class*='banner'], [class*='cookie'], "
                + "[id*='ad'], [id*='popup'], [id*='modal']"
            ).remove();

            // 图片去重：按文件名去重，最多保留 5 张
            Set<String> seenImgNames = new LinkedHashSet<>();
            document.select("img").forEach(img -> {
                String src = img.attr("abs:src");
                if (src == null || src.isBlank()) { img.remove(); return; }
                String name = src.replaceAll("\\?.*$", "").replaceAll(".*/", "").toLowerCase();
                if (!seenImgNames.add(name) || seenImgNames.size() > 5) img.remove();
            });

            String rawText = document.body().text();

            // 黑名单过滤：逐行移除含干扰词的行
            StringBuilder filtered = new StringBuilder();
            for (String line : rawText.split("\n")) {
                // 过滤短碎片行（少于 4 个字符且非纯数字/标点）
                String trimmed = line.trim();
                if (trimmed.length() < 4 && !trimmed.matches("[\\d.,，。、]+")) continue;
                boolean blocked = false;
                for (String pat : BLACKLIST) {
                    if (trimmed.matches(".*" + pat + ".*")) { blocked = true; break; }
                }
                if (!blocked) filtered.append(trimmed).append("\n");
            }

            String text = filtered.toString()
                    .replaceAll("[ \t]{2,}", " ")
                    .replaceAll("\n{3,}", "\n\n")
                    .trim();

            if (text.length() > 8000) {
                text = text.substring(0, 8000) + "\n\n[内容已截断，仅显示前 8000 字符]";
            }
            return text;
        } catch (Exception e) {
            return "Error scraping web page: " + e.getMessage();
        }
    }
}

