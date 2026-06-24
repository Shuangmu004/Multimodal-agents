package com.lin.aiagent.api.http;

import com.lin.aiagent.service.ChatHistoryService;
import com.lin.aiagent.support.web.ApiResponse;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 历史会话查询接口（基于双表结构）。CORS 由全局 {@code CorsWebFilter} 统一处理。
 */
@Slf4j
@RestController
@RequestMapping("/chat/history")
@RequiredArgsConstructor
public class ChatHistoryController {

    private final ChatHistoryService chatHistoryService;

    @GetMapping("/list")
    public Mono<ApiResponse<List<SessionVO>>> listSessions() {
        return Mono.fromCallable(() -> chatHistoryService.getSessionList().stream()
                        .map(dto -> {
                            SessionVO vo = new SessionVO();
                            vo.setSessionId(dto.sessionId());
                            vo.setTitle(dto.title());
                            vo.setUpdateTime(dto.updateTime());
                            return vo;
                        })
                        .collect(Collectors.toList()))
                .map(ApiResponse::ok)
                .subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/detail/{sessionId}")
    public Mono<ApiResponse<List<Map<String, Object>>>> getDetail(@PathVariable String sessionId) {
        return Mono.fromCallable(() -> chatHistoryService.getHistoryDetailForApi(sessionId))
                .map(ApiResponse::ok)
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Data
    public static class SessionVO {
        private String sessionId;
        private String title;
        private LocalDateTime updateTime;
    }
}
