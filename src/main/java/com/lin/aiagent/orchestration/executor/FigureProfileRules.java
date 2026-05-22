package com.lin.aiagent.orchestration.executor;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 人物/艺人/电竞选手类长文报告意图识别、规范标题与大纲（供 {@link com.lin.aiagent.integration.tools.LlmContextSearchTool} 等使用）。
 */
public final class FigureProfileRules {

    private static final Pattern THESHY_TOKEN = Pattern.compile(
            "(?i)theshy|the\\s*shy|姜承録");
    private static final Pattern JAY_CHOU_TOKEN = Pattern.compile(
            "(?i)周杰伦|周杰倫|jay\\s*chou");

    private static final Pattern ESPORTS = Pattern.compile(
            "(?i)theshy|电竞|电竞选手|职业选手|英雄联盟|\\blol\\b|\\blpl\\b|\\block\\b|选手简介|\\bworlds\\b|全球总决赛|邀请赛");
    private static final Pattern ENTERTAINMENT = Pattern.compile(
            "演员|歌手|歌星|影星|明星|艺人|爱豆|偶像|主持人|导演|影帝|影后|天王|天后|乐坛|影坛|"
                    + "代表作|专辑|单曲|金曲|演唱会|音乐节|影视作品|唱片|艺人简介|歌手简介");
    private static final Pattern POLICY_OR_PLACE_REPORT = Pattern.compile(
            "政策|行业|市场|经济|旅游|攻略|指南|数据报告|发展报告|白皮书|调研");

    private FigureProfileRules() {
    }

    /**
     * 是否应按「可交付人物专题」注入大纲与标题规范化（调用方需已排除技术/教程类 PDF）。
     */
    public static boolean isFigureProfilePdf(String query) {
        if (query == null || query.isBlank()) {
            return false;
        }
        if (isEsportsTopic(query)) {
            return true;
        }
        if (isEntertainmentTopic(query)) {
            return true;
        }
        String topic = extractTopicToken(query);
        return looksLikeSoloPersonNameTopic(topic, query);
    }

    public static boolean isEsportsTopic(String query) {
        return query != null && ESPORTS.matcher(query).find();
    }

    public static boolean isEntertainmentTopic(String query) {
        return query != null && ENTERTAINMENT.matcher(query).find();
    }

    public static String mandatoryOutlineBlock(String query) {
        if (!isFigureProfilePdf(query)) {
            return "";
        }
        if (isMultiFigureProfilePdf(query)) {
            return """

                    【双人/多人人物专题——交付级硬性要求（必须遵守）】
                    1. 首行 # 标题须为规范题名「TheShy、周杰伦 双人专题报告」（若仅涉及文中两位则固定此名），禁止使用用户原话口令（如「生成…PDF 带图片」）。
                    2. 正文须通篇中文（仅专有名词如 TheShy、LPL、专辑英文名可保留外文词）。须用两个大块二级标题分段，顺序建议：## TheShy（职业选手）→ ## 周杰伦（音乐人）；每块内再用 ### 写小标题。禁止用一段英文把两人混在一起敷衍。
                    3. TheShy 块须覆盖：概况与 ID、职业生涯/战队节点、主要成绩、打法风格与舆论印象。周杰伦块须覆盖：概况、音乐/演艺主线、代表作与重要舞台、荣誉与公众影响。
                    4. 禁止把英文新闻标题列表（如 Billboard 多条标题）当作正文；禁止在正文出现裸 URL 与「…」摘要墙。
                    5. 末尾 ## 参考来源：仅 2～4 条，每条严格为「站点或百科名：URL」一行，不得粘贴摘要段落。

                    """;
        }
        if (isEsportsTopic(query)) {
            return """
                    
                    【电竞选手/人物专题——交付级硬性要求（必须遵守）】
                    1. 首行 # 标题须为规范报告名，禁止使用用户原话（如「生成一份…PDF」）。TheShy 类请用「TheShy（姜承録）职业选手专题报告」或同等正式题名。除首行 # 外，禁止在正文任意位置重复粘贴整份报告标题当作段落或页眉。
                    2. 正文须通篇中文撰写；仅战队名、选手 ID、赛事缩写（如 LPL、Worlds、iG）等专有名词可保留英文，禁止英文整段传记或英文小节。
                    3. 必须包含以下二级标题（措辞可微调，不得删节）：## 概况与基本信息 ## 职业生涯与战队沿革 ## 主要成绩与荣誉 ## 技术风格与公众印象 ## 参考来源
                    4. 「参考来源」仅 2～4 条权威链接；禁止 wiki 多列表格残片、禁止弹幕/梗页、禁止分页导航文本。
                    5. 禁止写入与主题选手无关的电竞快讯（如其他队/其他明星选手的八卦标题）、数码产品广告/手机首销/「AI 日报」、公众号引流与「预约游戏关注微信」类文案；禁止粘贴「图片尺寸 宽×高」、B 站视频标签行（#…哔哩哔哩）、以及单独一行的裸 http(s) 链接（链接只能出现在「参考来源」）。
                    6. 「技术风格与公众印象」须用列表写出至少 2 条可核对要点，禁止在冒号或「如下」后只写选手名而无展开。写 S8 夺冠须写清「2018 年」全球总决赛，禁止出现「曾在2 年」等缺少年份的病句。
                    7. 「## 参考来源」下每条仅占一行，格式「中文站名：URL」，禁止同一行接英文成就、管道表或第二段说明文字。
                    
                    """;
        }
        return """
                
                【人物/艺人专题——交付级硬性要求（必须遵守）】
                1. 首行 # 须为规范报告名（如「王菲 人物专题报告」），禁止使用用户原话口令。
                2. 正文须通篇中文；作品名、专辑名、奖项、活动名可保留必要外文词，禁止英文整段介绍。
                3. 必须包含以下二级标题（措辞可微调，不得删节）：## 概况与基本信息 ## 演艺或音乐生涯 ## 代表作品与重要舞台 ## 主要荣誉与社会影响 ## 参考来源
                4. 「参考来源」仅 2～4 条权威链接（百科、官方工作室、主流媒体专访等）；禁止追星论坛水帖、八卦聚合页、分页导航与明显 SEO 垃圾页。
                
                """;
    }

    /**
     * 用户一句里同时点名的多位人物/选手（如「TheShy / 周杰伦」），需单独大纲与标题，避免只套单人模板。
     */
    public static boolean isMultiFigureProfilePdf(String query) {
        if (query == null || query.isBlank() || !isFigureProfilePdf(query)) {
            return false;
        }
        boolean shy = THESHY_TOKEN.matcher(query).find();
        boolean jay = JAY_CHOU_TOKEN.matcher(query).find();
        if (shy && jay) {
            return true;
        }
        String norm = query.replace('／', '/');
        if (norm.contains("/") && shy && JAY_CHOU_TOKEN.matcher(norm).find()) {
            return true;
        }
        if (norm.contains("/") && jay && THESHY_TOKEN.matcher(norm).find()) {
            return true;
        }
        return false;
    }

    public static String canonicalTitle(String query) {
        String q = query == null ? "" : query.trim();
        if (isMultiFigureProfilePdf(q)) {
            boolean shy = THESHY_TOKEN.matcher(q).find();
            boolean jay = JAY_CHOU_TOKEN.matcher(q).find();
            if (shy && jay) {
                return "TheShy、周杰伦 双人专题报告";
            }
            return "多人人物专题合集报告";
        }
        if (THESHY_TOKEN.matcher(q).find()) {
            return "TheShy（姜承録）职业选手专题报告";
        }
        String topic = extractTopicToken(q);
        if (topic.isBlank()) {
            return "专题研究报告";
        }
        if (topic.matches("(?i)[a-z][a-z0-9_-]{0,20}")) {
            String head = topic.substring(0, 1).toUpperCase();
            String tail = topic.length() > 1 ? topic.substring(1).toLowerCase() : "";
            return head + tail + " 人物专题报告";
        }
        if (isEntertainmentTopic(q) || looksLikeSoloPersonNameTopic(topic, q)) {
            return topic + " 人物专题报告";
        }
        if (isEsportsTopic(q)) {
            return topic + " 职业选手专题报告";
        }
        return topic + " 专题报告";
    }

    static String extractTopicToken(String query) {
        if (query == null) {
            return "";
        }
        Matcher m = Pattern.compile("关于\\s*([^\\s的]{1,28}?)\\s*的(?:带图)?(?:pdf|PDF|报告)").matcher(query);
        if (m.find()) {
            return m.group(1).trim();
        }
        m = Pattern.compile("(?:生成|做|写)(?:一份|一个)?\\s*([^\\s的]{1,28}?)\\s*的(?:带图)?(?:pdf|PDF|报告)").matcher(query);
        if (m.find()) {
            return m.group(1).trim();
        }
        m = Pattern.compile("一份\\s*([^\\s的]{1,28}?)\\s*的(?:带图)?").matcher(query);
        if (m.find()) {
            return m.group(1).trim();
        }
        m = Pattern.compile("(?:^|[\\s，,])([\\u4e00-\\u9fff]{2,8})\\s*的(?:带图)?(?:pdf|PDF|报告)").matcher(query);
        if (m.find()) {
            return m.group(1).trim();
        }
        return "";
    }

    private static boolean looksLikeSoloPersonNameTopic(String topic, String fullQuery) {
        if (topic == null || topic.isBlank() || fullQuery == null) {
            return false;
        }
        if (topic.length() < 2 || topic.length() > 8) {
            return false;
        }
        if (!topic.matches("^[\u4e00-\u9fff·•\\s]{2,12}$")) {
            return false;
        }
        String compact = topic.replaceAll("[·•\\s]", "");
        if (compact.length() < 2 || compact.length() > 8) {
            return false;
        }
        if (compact.matches(".*[市县区省国州盟旗村乡]$")) {
            return false;
        }
        if (POLICY_OR_PLACE_REPORT.matcher(fullQuery).find()) {
            return false;
        }
        boolean wantsDoc = fullQuery.contains("pdf") || fullQuery.contains("PDF") || fullQuery.contains("报告");
        return wantsDoc;
    }
}
