package com.horsecoder.common.whuTalent.core.flow.Memory.code;

import cc.eamon.open.flow.core.FlowEngine;
import cc.eamon.open.flow.core.stereotype.Flow;
import cc.eamon.open.flow.spring.FlowComponent;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.horsecoder.common.whuTalent.core.flow.Memory.client.LlmClient;

/**
 * N6.5 语义筛选：LLM 从裁决后的事实里挑出"与问题直接相关的事实"，
 * 输出其 value 原样 {values:[...]}；Java 的 Aggregate 只对这个列表做算术。
 *
 * 职责划分（泛化三原则）：LLM 负责语义（相关性判断，动态、通用），Java 负责算术（可靠、可解释）。
 * 兜底：LLM 未配置/失败时，退化为"提取所有事实的 value"（保持旧行为，不更差）。
 */
@FlowComponent
public class FlowCodeSemanticFilter {

    @Flow("FLOW_CODE_SEMANTIC_FILTER")
    public void semanticFilter(String queryPlanJson, String evidenceJson) {
        JSONObject plan = JSON.parseObject(queryPlanJson);
        JSONObject evidence = JSON.parseObject(evidenceJson);

        String question = plan == null ? "" : plan.getString("question");
        String operation = plan == null ? "PLAIN" : plan.getString("operation");
        JSONArray facts = evidence == null ? null : evidence.getJSONArray("resolved_facts");

        JSONObject filtered;
        if (LlmClient.isConfigured()) {
            filtered = filterWithLlm(question, operation, facts);
            if (filtered == null) {
                filtered = fallbackFilter(facts);
            }
        } else {
            filtered = fallbackFilter(facts);
        }
        FlowEngine.instance().register("filtered_result", filtered.toJSONString());
    }

    /** LLM 语义筛选：挑出与问题直接相关的事实，输出其 value 原样 */
    private JSONObject filterWithLlm(String question, String operation, JSONArray facts) {
        if (!LlmClient.isConfigured()) {
            return null;
        }
        String system = "你是相关事实筛选器。给定一个问题和一组记忆事实（JSON 数组），"
                + "找出与问题直接相关的所有事实，把它们的 value 字段按原样输出成 JSON 对象："
                + "{\"values\": [\"value原样字符串\"]}。只输出 JSON 对象、不要任何解释。"
                + "判断标准：该事实是否与问题所问的对象/事件/数值直接相关；与问题无关的事实不要输出。"
                + "value 保持原样输出，不要改写、不要转换形式。";
        String user = "问题：" + question
                + "\n操作类型：" + operation
                + "\n事实列表：" + (facts == null ? "[]" : facts.toJSONString());
        String resp = LlmClient.chat(system, user);
        if (resp == null) {
            return null;
        }
        try {
            String cleaned = resp.trim();
            if (cleaned.startsWith("```")) {
                int first = cleaned.indexOf('\n');
                if (first >= 0) {
                    cleaned = cleaned.substring(first + 1);
                }
                int last = cleaned.lastIndexOf("```");
                if (last >= 0) {
                    cleaned = cleaned.substring(0, last);
                }
            }
            JSONObject obj = JSON.parseObject(cleaned.trim());
            if (obj == null || obj.getJSONArray("values") == null) {
                return null;
            }
            return obj;
        } catch (Exception e) {
            return null;
        }
    }

    /** 兜底：提取所有事实的 value（旧行为） */
    private JSONObject fallbackFilter(JSONArray facts) {
        JSONObject filtered = new JSONObject();
        JSONArray values = new JSONArray();
        if (facts != null) {
            for (int i = 0; i < facts.size(); i++) {
                JSONObject f = facts.getJSONObject(i);
                if (f != null && f.getString("value") != null) {
                    values.add(f.getString("value"));
                }
            }
        }
        filtered.put("values", values);
        return filtered;
    }
}
