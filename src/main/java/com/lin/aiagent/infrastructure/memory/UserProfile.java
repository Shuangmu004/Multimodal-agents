package com.lin.aiagent.infrastructure.memory;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 用户结构化画像（左脑 POJO）
 * 存储精确可控的明线标签，与 PGVector 语义记忆互补。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserProfile {

    /** 用户唯一标识（sessionId 或账号 ID）*/
    private String userId;

    /** 职业 / 身份，例如：程序员、学生、自由职业者 */
    private String role;

    /** 预算等级：LOW / MEDIUM / HIGH */
    private String budgetLevel;

    /** 饮食忌口清单，例如：["香菜", "花生", "海鲜"] */
    private List<String> foodRestrictions;

    /** 兴趣偏好，例如：["科技", "旅行", "音乐"] */
    private List<String> interests;

    /** 所在城市 */
    private String city;

    /** 备注（用户自定义补充信息）*/
    private String notes;

    /**
     * 将结构化画像格式化为适合注入 System Prompt 的文本。
     */
    public String toPromptString() {
        StringBuilder sb = new StringBuilder();
        if (role != null && !role.isBlank()) sb.append("职业身份：").append(role).append("；");
        if (budgetLevel != null && !budgetLevel.isBlank()) sb.append("预算等级：").append(budgetLevel).append("；");
        if (city != null && !city.isBlank()) sb.append("所在城市：").append(city).append("；");
        if (foodRestrictions != null && !foodRestrictions.isEmpty())
            sb.append("饮食忌口：").append(String.join(",", foodRestrictions)).append("；");
        if (interests != null && !interests.isEmpty())
            sb.append("兴趣偏好：").append(String.join(",", interests)).append("；");
        if (notes != null && !notes.isBlank()) sb.append("补充信息：").append(notes).append("；");
        return sb.toString();
    }
}

