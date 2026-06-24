package com.lin.aiagent.api.http;

import com.lin.aiagent.support.LinAgentConstants;
import com.lin.aiagent.service.memory.SemanticMemoryService;
import com.lin.aiagent.service.memory.SemanticMemoryService.MemoryItem;
import com.lin.aiagent.infrastructure.memory.UserProfile;
import com.lin.aiagent.service.memory.UserProfileService;
import com.lin.aiagent.support.web.ApiResponse;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;

/**
 * 用户画像（Persona）控制台 API
 */
@RestController
@RequestMapping("/persona")
@RequiredArgsConstructor
@Slf4j
public class PersonaController {

    private final UserProfileService userProfileService;
    private final SemanticMemoryService semanticMemoryService;

    @GetMapping("/profile")
    public Mono<ApiResponse<Map<String, Object>>> getPersona(
            @RequestHeader(value = "X-User-Id", required = false) String xUserId) {
        return Mono.fromCallable(() -> {
                    String userId = effectiveUserId(xUserId);
                    UserProfile profile = userProfileService.getProfile(userId)
                            .orElse(UserProfile.builder().userId(userId).build());
                    List<MemoryItem> memories = semanticMemoryService.getRecentMemories(userId, 10);
                    return ApiResponse.ok(Map.<String, Object>of(
                            "userId", userId,
                            "basicInfo", profile,
                            "aiMemories", memories));
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    @PutMapping("/basic")
    public Mono<ApiResponse<UserProfile>> updateBasicProfile(
            @RequestHeader(value = "X-User-Id", required = false) String xUserId,
            @RequestBody UserProfile patch) {
        return Mono.fromCallable(() -> {
                    if (patch == null) {
                        throw new IllegalArgumentException("请求体不能为空");
                    }
                    patch.setUserId(effectiveUserId(xUserId));
                    UserProfile updated = userProfileService.updateProfile(patch);
                    return ApiResponse.ok(updated);
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    @DeleteMapping("/memory/{id}")
    public Mono<ApiResponse<Map<String, String>>> deleteMemory(@PathVariable String id) {
        return Mono.fromCallable(() -> {
                    if (id == null || id.isBlank()) {
                        throw new IllegalArgumentException("id 不能为空");
                    }
                    semanticMemoryService.deleteMemory(id);
                    return ApiResponse.ok(Map.of("status", "deleted", "id", id));
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    @PostMapping("/memory/correct")
    public Mono<ApiResponse<Map<String, String>>> correctMemory(
            @RequestHeader(value = "X-User-Id", required = false) String xUserId,
            @RequestBody CorrectMemoryRequest req) {
        return Mono.fromCallable(() -> {
                    if (req == null || req.getNewFact() == null || req.getNewFact().isBlank()) {
                        throw new IllegalArgumentException("newFact 不能为空");
                    }
                    String userId = effectiveUserId(xUserId);
                    semanticMemoryService.addMemory(userId, req.getNewFact());
                    return ApiResponse.ok(Map.of("status", "saved", "userId", userId, "fact", req.getNewFact()));
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    private String effectiveUserId(String xUserId) {
        if (xUserId == null || xUserId.isBlank()) {
            return LinAgentConstants.DEFAULT_USER_ID;
        }
        return xUserId;
    }

    @Data
    public static class CorrectMemoryRequest {
        private String newFact;
    }
}
