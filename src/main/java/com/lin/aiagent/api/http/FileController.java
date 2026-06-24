package com.lin.aiagent.api.http;

import com.lin.aiagent.support.constant.FileConstant;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 文件下载接口：将 tmp/ 目录下的文件暴露给前端下载。CORS 由全局 {@code CorsWebFilter} 统一处理；
 * 错误（非法路径 / 文件不存在）以 {@link ResponseStatusException} 抛出，交由全局异常处理器统一封装。
 */
@RestController
@RequestMapping("/files")
public class FileController {

    @GetMapping("/download")
    public Mono<Void> downloadFile(ServerWebExchange exchange, @RequestParam("path") String relativePath) {
        return Mono.fromCallable(() -> resolveAllowedFile(relativePath))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(file -> {
                    if (file == null) {
                        return Mono.error(new ResponseStatusException(HttpStatus.FORBIDDEN, "非法的文件路径"));
                    }
                    if (!file.exists() || !file.isFile()) {
                        return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在"));
                    }
                    var response = exchange.getResponse();
                    response.setStatusCode(HttpStatus.OK);
                    response.getHeaders().setContentType(MediaType.parseMediaType(getContentType(file.getName())));
                    response.getHeaders().setContentDisposition(
                            ContentDisposition.attachment()
                                    .filename(file.getName(), StandardCharsets.UTF_8)
                                    .build());
                    response.getHeaders().setContentLength(file.length());
                    return response.writeWith(DataBufferUtils.read(
                            new FileSystemResource(file),
                            response.bufferFactory(),
                            4096));
                });
    }

    private File resolveAllowedFile(String relativePath) {
        String safePath = relativePath.replace("\\\\", "/")
                .replaceAll("\\.\\.", "")
                .replaceAll("^/+", "");
        Path filePath = Paths.get(FileConstant.FILE_SAVE_DIR, safePath).normalize();
        Path baseDir = Paths.get(FileConstant.FILE_SAVE_DIR).normalize();
        if (!filePath.startsWith(baseDir)) {
            return null;
        }
        return filePath.toFile();
    }

    private String getContentType(String fileName) {
        String lower = fileName.toLowerCase();
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".txt")) return "text/plain; charset=UTF-8";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (lower.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        return "application/octet-stream";
    }
}
