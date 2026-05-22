package com.lin.aiagent.integration.tools;

import cn.hutool.core.io.FileUtil;
import cn.hutool.http.HttpUtil;
import com.lin.aiagent.support.constant.FileConstant;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.io.File;

/**
 * 资源下载工具
 */
public class ResourceDownloadTool {

    private static final String RELATIVE_DIR = "download";

    @Tool(description = "Download a resource (image, file, etc.) from a given URL and save it locally")
    public String downloadResource(
            @ToolParam(description = "URL of the resource to download") String url,
            @ToolParam(description = "Name of the file to save the downloaded resource") String fileName) {
        String fileDir = FileConstant.FILE_SAVE_DIR + "/" + RELATIVE_DIR;
        String filePath = fileDir + "/" + fileName;
        try {
            FileUtil.mkdir(fileDir);
            HttpUtil.downloadFile(url, new File(filePath));
            return "Resource downloaded successfully. File name: " + fileName
                    + ". Download path: /api/files/download?path=" + RELATIVE_DIR + "/" + fileName;
        } catch (Exception e) {
            return "Error downloading resource: " + e.getMessage();
        }
    }
}

