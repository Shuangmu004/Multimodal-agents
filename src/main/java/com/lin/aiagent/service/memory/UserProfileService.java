package com.lin.aiagent.service.memory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.lin.aiagent.infrastructure.memory.UserProfile;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * 用户结构化画像服务（左脑）
 * 使用 PostgreSQL JSONB 列持久化存储，支持动态字段扩展，重启后数据不丢失。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UserProfileService {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    private static final String UPSERT_SQL =
            "INSERT INTO user_profiles (user_id, profile_data, update_time) " +
            "VALUES (?, ?::jsonb, CURRENT_TIMESTAMP) " +
            "ON CONFLICT (user_id) DO UPDATE SET " +
            "profile_data = EXCLUDED.profile_data, " +
            "update_time = CURRENT_TIMESTAMP";

    private static final String SELECT_SQL =
            "SELECT profile_data::text FROM user_profiles WHERE user_id = ?";

    /**
     * 获取用户画像，不存在时返回空 Optional。
     */
    public Optional<UserProfile> getProfile(String userId) {
        if (userId == null || userId.isBlank()) return Optional.empty();
        try {
            return jdbcTemplate.query(SELECT_SQL, rs -> {
                if (!rs.next()) return Optional.empty();
                String json = rs.getString(1);
                if (json == null || json.isBlank()) return Optional.empty();
                try {
                    return Optional.ofNullable(objectMapper.readValue(json, UserProfile.class));
                } catch (JsonProcessingException e) {
                    log.warn("[Persona] Failed to deserialize profile for userId={}: {}", userId, e.getMessage());
                    return Optional.empty();
                }
            }, userId);
        } catch (Exception e) {
            log.warn("[Persona] getProfile failed for userId={}: {}", userId, e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 创建或全量更新用户画像（UPSERT）。
     */
    public UserProfile saveProfile(UserProfile profile) {
        if (profile == null || profile.getUserId() == null || profile.getUserId().isBlank()) {
            throw new IllegalArgumentException("UserProfile 和 userId 不能为空");
        }
        try {
            String json = objectMapper.writeValueAsString(profile);
            jdbcTemplate.update(UPSERT_SQL, profile.getUserId(), json);
            log.info("[Persona] Profile saved for userId={}", profile.getUserId());
            return profile;
        } catch (JsonProcessingException e) {
            log.error("[Persona] Failed to serialize profile for userId={}: {}", profile.getUserId(), e.getMessage());
            throw new RuntimeException("画像序列化失败", e);
        }
    }

    /**
     * 局部更新用户画像（仅更新非 null 字段）。
     */
    public UserProfile updateProfile(UserProfile patch) {
        if (patch == null || patch.getUserId() == null || patch.getUserId().isBlank()) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        UserProfile existing = getProfile(patch.getUserId())
                .orElse(UserProfile.builder().userId(patch.getUserId()).build());
        if (patch.getRole() != null) existing.setRole(patch.getRole());
        if (patch.getBudgetLevel() != null) existing.setBudgetLevel(patch.getBudgetLevel());
        if (patch.getFoodRestrictions() != null) existing.setFoodRestrictions(patch.getFoodRestrictions());
        if (patch.getInterests() != null) existing.setInterests(patch.getInterests());
        if (patch.getCity() != null) existing.setCity(patch.getCity());
        if (patch.getNotes() != null) existing.setNotes(patch.getNotes());
        return saveProfile(existing);
    }

    /**
     * 删除用户画像。
     */
    public void deleteProfile(String userId) {
        if (userId == null || userId.isBlank()) return;
        jdbcTemplate.update("DELETE FROM user_profiles WHERE user_id = ?", userId);
        log.info("[Persona] Profile deleted for userId={}", userId);
    }
}

