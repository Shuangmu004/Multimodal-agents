package com.lin.aiagent.api.http;

import com.lin.aiagent.service.ChatHistoryService;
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
 * 历史会话查询接口（基于双表结构）
 */
@Slf4j
@RestController
@RequestMapping("/chat/history")
@CrossOrigin(originPatterns = "*")
@RequiredArgsConstructor
public class ChatHistoryController {

    private final ChatHistoryService chatHistoryService;

    @GetMapping("/list")
    public Mono<List<SessionVO>> listSessions() {
        return Mono.fromCallable(() -> chatHistoryService.getSessionList().stream()
                        .map(dto -> {
                            SessionVO vo = new SessionVO();
                            vo.setSessionId(dto.sessionId());
                            vo.setTitle(dto.title());
                            vo.setUpdateTime(dto.updateTime());
                            return vo;
                        })
                        .collect(Collectors.toList()))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/detail/{sessionId}")
    public Mono<List<Map<String, Object>>> getDetail(@PathVariable String sessionId) {
        return Mono.fromCallable(() -> chatHistoryService.getHistoryDetailForApi(sessionId))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Data
    public static class SessionVO {
        private String sessionId;
        private String title;
        private LocalDateTime updateTime;
    }
}
