package com.lin.aiagent.api.http;

import com.lin.aiagent.support.LinAgentConstants;
import com.lin.aiagent.service.memory.SemanticMemoryService;
import com.lin.aiagent.service.memory.SemanticMemoryService.MemoryItem;
import com.lin.aiagent.infrastructure.memory.UserProfile;
import com.lin.aiagent.service.memory.UserProfileService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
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
    public Mono<ResponseEntity<Map<String, Object>>> getPersona(
            @RequestHeader(value = "X-User-Id", required = false) String xUserId) {
        return Mono.fromCallable(() -> {
                    String userId = effectiveUserId(xUserId);
                    UserProfile profile = userProfileService.getProfile(userId)
                            .orElse(UserProfile.builder().userId(userId).build());
                    List<MemoryItem> memories = semanticMemoryService.getRecentMemories(userId, 10);
                    return ResponseEntity.ok(Map.<String, Object>of(
                            "userId", userId,
                            "basicInfo", profile,
                            "aiMemories", memories
                    ));
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    @PutMapping("/basic")
    public Mono<ResponseEntity<UserProfile>> updateBasicProfile(
            @RequestHeader(value = "X-User-Id", required = false) String xUserId,
            @RequestBody UserProfile patch) {
        return Mono.<ResponseEntity<UserProfile>>fromCallable(() -> {
                    if (patch == null) {
                        return ResponseEntity.<UserProfile>badRequest().build();
                    }
                    patch.setUserId(effectiveUserId(xUserId));
                    UserProfile updated = userProfileService.updateProfile(patch);
                    return ResponseEntity.ok(updated);
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    @DeleteMapping("/memory/{id}")
    public Mono<ResponseEntity<Map<String, String>>> deleteMemory(@PathVariable String id) {
        return Mono.fromCallable(() -> {
                    if (id == null || id.isBlank()) {
                        return ResponseEntity.<Map<String, String>>badRequest().body(Map.of("error", "id 不能为空"));
                    }
                    semanticMemoryService.deleteMemory(id);
                    return ResponseEntity.ok(Map.of("status", "deleted", "id", id));
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    @PostMapping("/memory/correct")
    public Mono<ResponseEntity<Map<String, String>>> correctMemory(
            @RequestHeader(value = "X-User-Id", required = false) String xUserId,
            @RequestBody CorrectMemoryRequest req) {
        return Mono.fromCallable(() -> {
                    if (req == null || req.getNewFact() == null || req.getNewFact().isBlank()) {
                        return ResponseEntity.<Map<String, String>>badRequest().body(Map.of("error", "newFact 不能为空"));
                    }
                    String userId = effectiveUserId(xUserId);
                    semanticMemoryService.addMemory(userId, req.getNewFact());
                    return ResponseEntity.ok(Map.of("status", "saved", "userId", userId, "fact", req.getNewFact()));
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
