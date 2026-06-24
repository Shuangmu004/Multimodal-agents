package com.lin.aiagent.agent.base;

import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.extern.slf4j.Slf4j;

/**
 * ReAct (Reasoning and Acting) 模式的代理抽象类
 * 实现了思考-行动的循环模式
 */
@EqualsAndHashCode(callSuper = true)
@Data
@Slf4j
public abstract class ReActAgent extends BaseAgent {

    /**
     * 处理当前状态并决定下一步行动
     *
     * @return 是否需要执行行动，true表示需要执行，false表示不需要执行
     */
    public abstract boolean think();

    /**
     * 执行决定的行动
     *
     * @return 行动执行结果
     */
    public abstract String act();

    /**
     * 执行单个步骤：思考和行动
     *
     * @return 步骤执行结果
     */
    @Override
    public String step() {
        try {
            // 先思考
            boolean shouldAct = think();
            if (!shouldAct) {
                // think() 返回 false 说明模型已直接给出答案，无需继续循环
                setState(com.lin.aiagent.agent.model.AgentState.FINISHED);
                return "思考完成 - 直接回答，无需行动";
            }
            // 工具执行完毕后，标记下一次 think() 为最终回答轮次（用 chunk 事件推送打字机效果）
            String actResult = act();
            setFinalAnswer(true);
            return actResult;
        } catch (Exception e) {
            log.error("[ReActAgent] 步骤执行失败", e);
            setState(com.lin.aiagent.agent.model.AgentState.FINISHED);
            return "步骤执行失败：" + e.getMessage();
        }
    }

}

