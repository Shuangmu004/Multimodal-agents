package com.lin.aiagent.integration.tools;

import cn.hutool.core.io.FileUtil;
import com.lin.aiagent.support.constant.FileConstant;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 文件操作工具类（提供文件读写功能）
 */
public class FileOperationTool {

    private static final String RELATIVE_DIR = "file";
    private final String FILE_DIR = FileConstant.FILE_SAVE_DIR + "/" + RELATIVE_DIR;

    @Tool(description = "Read content from a file")
    public String readFile(@ToolParam(description = "Name of a file to read") String fileName) {
        String filePath = FILE_DIR + "/" + fileName;
        try {
            return FileUtil.readUtf8String(filePath);
        } catch (Exception e) {
            return "Error reading file: " + e.getMessage();
        }
    }

    @Tool(description = "Write content to a file")
    public String writeFile(@ToolParam(description = "Name of the file to write") String fileName,
                            @ToolParam(description = "Content to write to the file") String content) {
        String filePath = FILE_DIR + "/" + fileName;
        try {
            FileUtil.mkdir(FILE_DIR);
            FileUtil.writeUtf8String(content, filePath);
            return "File written successfully. File name: " + fileName
                    + ". Download path: /api/files/download?path=" + RELATIVE_DIR + "/" + fileName;
        } catch (Exception e) {
            return "Error writing to file: " + e.getMessage();
        }
    }
}

