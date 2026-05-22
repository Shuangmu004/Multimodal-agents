package com.lin.aiagent.integration.tools;

import org.springframework.ai.tool.annotation.Tool;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * 时间工具：返回当前真实日期和时间，避免大模型产生时间幻觉
 */
public class TimeTool {

    @Tool(description = "Get the current real date and time (Beijing Time). " +
            "ONLY call this tool when the user explicitly asks about the current time, today's date, " +
            "day of week, or current year/month. " +
            "Do NOT call this tool for general questions that do not require knowing the exact time.")
    public String getCurrentTime() {
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm:ss EEEE", java.util.Locale.CHINESE);
        String formatted = now.format(formatter);
        return "当前时间（北京时间）: " + formatted +
                "。请以此为基准判断“最新”“近期”等时间语境，不得根据训练数据自行假设当前时间。";
    }
}
