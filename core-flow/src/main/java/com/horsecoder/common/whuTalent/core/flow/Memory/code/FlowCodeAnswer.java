package com.horsecoder.common.whuTalent.core.flow.Memory.code;

import cc.eamon.open.flow.core.FlowEngine;
import cc.eamon.open.flow.core.stereotype.Flow;
import cc.eamon.open.flow.spring.FlowComponent;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.horsecoder.common.whuTalent.core.flow.Memory.client.LlmClient;

/**
 * N8 作答：优先采用确定性计算结果，避免 LLM 心算错误。
 * 有 LLM：注入证据（事实/偏好/片段）+ 计算结果作答，证据不足回答"未提及"；
 *   LLM 失败重试一次（并发下偶发失败）。
 * 无 LLM/重试仍失败：保守兜底——有计算结果返回结果 value，否则"未提及"
 *   （不再返回 facts[0].value，那是 P1 冒烟期的临时逻辑，会输出误导性答案）。
 */
@FlowComponent
public class FlowCodeAnswer {

    @Flow("FLOW_CODE_ANSWER")
    public void answer(String evidenceJson, String computedResultJson, String question) {
        JSONObject computed = JSON.parseObject(computedResultJson);
        String answer = null;
        if (LlmClient.isConfigured()) {
            String system = "你是记忆助手。根据提供的记忆证据回答用户问题，证据不足时回答\"未提及\"。"
                    + "偏好要体现为个性化建议；数值题给出明确数值。"
                    + "如果\"确定性计算结果\"里有 value，且与记忆证据一致，则采用它；"
                    + "如果计算结果与证据明显矛盾（如证据中的数值之和与计算结果差异很大），以证据为准自行判断，不要盲从计算结果。";
            String user = "问题：" + question
                    + "\n\n确定性计算结果（JSON）：\n" + computedResultJson
                    + "\n\n记忆证据（JSON）：\n" + evidenceJson;
            answer = LlmClient.chat(system, user);
            if (answer == null) {
                answer = LlmClient.chat(system, user);   // 重试一次
            }
        }
        if (answer == null) {
            answer = template(computed);
        }
        FlowEngine.instance().register("answer", answer);
    }

    private String template(JSONObject computed) {
        if (computed != null && computed.get("value") != null) {
            return String.valueOf(computed.get("value"));
        }
        return "未提及";
    }
}
