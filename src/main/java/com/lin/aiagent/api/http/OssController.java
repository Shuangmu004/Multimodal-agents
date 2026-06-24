package com.lin.aiagent.api.http;

import com.lin.aiagent.service.OssService;
import com.lin.aiagent.support.web.ApiResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.Map;

/**
 * OSS 预签名 URL 控制器。
 */
@RestController
@RequestMapping("/oss")
@RequiredArgsConstructor
@Slf4j
public class OssController {

    private final OssService ossService;

    @GetMapping("/presigned-url")
    public Mono<ApiResponse<Map<String, String>>> getPresignedUrl(
            @RequestParam(defaultValue = "image.jpg") String fileName) {
        return Mono.fromCallable(() -> {
                    OssService.OssPresignedResult result = ossService.generatePresignedUrl(fileName);
                    return ApiResponse.ok(Map.of(
                            "uploadUrl", result.uploadUrl(),
                            "accessUrl", result.accessUrl()));
                })
                .subscribeOn(Schedulers.boundedElastic());
    }
}
