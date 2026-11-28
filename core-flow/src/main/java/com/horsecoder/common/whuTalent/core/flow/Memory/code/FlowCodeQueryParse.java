package com.horsecoder.common.whuTalent.core.flow.Memory.code;

import cc.eamon.open.flow.core.FlowEngine;
import cc.eamon.open.flow.core.stereotype.Flow;
import cc.eamon.open.flow.spring.FlowComponent;
import com.alibaba.fastjson.JSONObject;
import com.horsecoder.common.whuTalent.core.flow.Memory.store.MemoryStore;

/**
 * N3 问题解析：把自然语言问题解析成操作枚举 + 关键词（确定性规则，无 LLM）。
 *
 * operation 枚举：
 *   COUNT    —— how many / how much（数个数）
 *   SUM      —— how much total / spend / cost（求和）
 *   DIFF     —— save / instead of / difference（求差）
 *   DATE_DIFF—— how long / days passed（日期差）
 *   FREQUENCY—— how often（频率，取最新）
 *   PLAIN    —— 其他（直接检索作答）
 */
@FlowComponent
public class FlowCodeQueryParse {

    @Flow("FLOW_CODE_QUERY_PARSE")
    public void queryParse(String question) {
        JSONObject plan = new JSONObject();
        plan.put("question", question);
        plan.put("operation", detectOperation(question));
        plan.put("keywords", MemoryStore.tokenize(question));
        FlowEngine.instance().register("query_plan", plan.toJSONString());
    }

    private String detectOperation(String q) {
        String lq = q == null ? "" : q.toLowerCase();
        if (lq.contains("how many days") || lq.contains("days passed") || lq.contains("days between")) {
            return "DATE_DIFF";
        }
        if (lq.contains("how long")) {
            return "DATE_DIFF";
        }
        if (lq.contains("how often") || lq.contains("how frequently")) {
            return "FREQUENCY";
        }
        if (lq.contains("save") || lq.contains("instead of") || lq.contains("difference")
                || lq.contains(" vs ") || lq.contains("compare")) {
            return "DIFF";
        }
        if ((lq.contains("how much") || lq.contains("total"))
                && (lq.contains("spend") || lq.contains("cost") || lq.contains("pay") || lq.contains("workshop"))) {
            return "SUM";
        }
        if (lq.contains("how many") || lq.contains("how much")) {
            return "COUNT";
        }
        return "PLAIN";
    }
}
