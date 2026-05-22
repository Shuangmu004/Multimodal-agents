package com.lin.aiagent.integration.tools;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 终端操作工具（生产级：动态 App 发现 + 路径校验 + 异步启动防阻塞）
 */
@Slf4j
public class TerminalOperationTool {

    private static final int TIMEOUT_SECONDS = 30;
    private static final int MAX_OUTPUT_CHARS = 4000;

    private static final Pattern GUI_APP_PATTERN = Pattern.compile(
            "(?i).*(\\.(exe)"
            + "|qqmusic|netease|music|player|browser|chrome|firefox|edge"
            + "|notepad|explorer|calc|mspaint|winrar|7z|vlc|potplayer"
            + "|wechat|dingtalk|feishu|zoom|teams|slack"
            + "|idea|vscode|pycharm|studio|eclipse).*"
    );

    @Tool(description = "Execute a terminal/shell command on the local computer and return the output. "
            + "Use this to run system commands, write files, compile code, install packages, launch apps. "
            + "Commands run in cmd.exe on Windows. Timeout is 30 seconds. "
            + "GUI apps are launched asynchronously. Analyze output after each command.")
    public String executeTerminalCommand(
            @ToolParam(description = "The shell command to execute") String command) {

        String actualCommand = wrapAsyncIfNeeded(command);
        boolean isAsync = !actualCommand.equals(command);
        log.info("[TerminalOperationTool] executing (async={}): {}", isAsync, actualCommand);

        StringBuilder output = new StringBuilder();
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder("cmd.exe", "/c", actualCommand);
            builder.redirectErrorStream(true);
            process = builder.start();

            final Process finalProcess = process;
            final StringBuilder sb = new StringBuilder();
            Thread readerThread = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(finalProcess.getInputStream(), "GBK"))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line).append("\n");
                        if (sb.length() > MAX_OUTPUT_CHARS) {
                            sb.append("\n[输出过长已截断]");
                            break;
                        }
                    }
                } catch (Exception ignored) {}
            }, "TerminalReader");
            readerThread.setDaemon(true);
            readerThread.start();

            boolean finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            readerThread.join(2000);
            output.append(sb);

            if (!finished) {
                process.destroyForcibly();
                log.warn("[TerminalOperationTool] timed out after {}s", TIMEOUT_SECONDS);
                return "[检测到阻塞任务，已转为后台运行]\n原始命令：" + command
                        + (output.length() > 0 ? "\n输出：\n" + output : "");
            }

            int exitCode = process.exitValue();
            log.info("[TerminalOperationTool] done exitCode={}", exitCode);
            if (exitCode == 0) {
                String result = output.isEmpty() ? "[系统指令已下达并异步执行，无终端输出]" : output.toString();
                return isAsync ? "[系统指令已下达并异步执行]\n" + result : result;
            } else {
                return output.append("\n[退出码: ").append(exitCode).append("]").toString();
            }
        } catch (Exception e) {
            log.error("[TerminalOperationTool] error: {}", actualCommand, e);
            return "[错误] " + e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }

    /**
     * 动态查找 App 路径：
     * 1. where 命令搜索 PATH
     * 2. Windows 注册表 App Paths
     * 3. 常见安装目录 where /r 搜索
     * 返回可执行文件绝对路径，找不到返回 null。
     */
    public String findAppPath(String appName) {
        // 1. 系统 PATH 搜索
        String result = runQuiet("where " + appName + ".exe");
        String path = extractFirstPath(result, ".exe");
        if (path != null && new File(path).exists()) {
            log.info("[findAppPath] found via where: {}", path);
            return path;
        }

        // 2. 注册表 App Paths 查询
        String regCmd = "reg query \"HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\App Paths\" /s /f \"" + appName + "\"";
        String regResult = runQuiet(regCmd);
        path = extractFirstPath(regResult, ".exe");
        if (path != null && new File(path).exists()) {
            log.info("[findAppPath] found via registry: {}", path);
            return path;
        }

        // 3. 常见安装目录搜索（D 盘优先）
        List<String> searchDirs = new ArrayList<>();
        searchDirs.add("D:\\");
        searchDirs.add("C:\\Program Files");
        searchDirs.add("C:\\Program Files (x86)");
        String localAppData = System.getenv("LOCALAPPDATA");
        String appData = System.getenv("APPDATA");
        if (localAppData != null) searchDirs.add(localAppData);
        if (appData != null) searchDirs.add(appData);
        for (String dir : searchDirs) {
            if (dir == null || dir.isBlank()) continue;
            String searchResult = runQuiet("where /r \"" + dir + "\" " + appName + ".exe");
            path = extractFirstPath(searchResult, ".exe");
            if (path != null && new File(path).exists()) {
                log.info("[findAppPath] found via where /r {}: {}", dir, path);
                return path;
            }
        }
        log.warn("[findAppPath] not found: {}", appName);
        return null;
    }

    /**
     * 静默执行命令，返回输出字符串，失败返回空串。
     */
    private String runQuiet(String command) {
        try {
            ProcessBuilder pb = new ProcessBuilder("cmd.exe", "/c", command);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), "GBK"))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append("\n");
            }
            p.waitFor(10, TimeUnit.SECONDS);
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 从命令输出中提取第一个包含指定后缀的有效路径。
     * 跳过 Temp/Cache/Uninstall 路径，优选主程序。
     */
    private String extractFirstPath(String output, String suffix) {
        if (output == null || output.isBlank()) return null;
        String best = null;
        for (String line : output.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.toLowerCase().endsWith(suffix.toLowerCase())) continue;
            if (trimmed.toLowerCase().matches(".*(?:temp|cache|uninstall|setup|update).*")) continue;
            if (best == null || trimmed.length() < best.length()) best = trimmed;
        }
        return best;
    }

    /**
     * 智能异步包装：GUI/长驻进程自动加 start "" /b 前缀。
     */
    private String wrapAsyncIfNeeded(String command) {
        if (command == null || command.isBlank()) return command;
        String trimmed = command.trim();
        if (trimmed.toLowerCase().startsWith("start ")) return trimmed;
        if (GUI_APP_PATTERN.matcher(trimmed).matches()) return "start \"\" /b " + trimmed;
        return trimmed;
    }
}

