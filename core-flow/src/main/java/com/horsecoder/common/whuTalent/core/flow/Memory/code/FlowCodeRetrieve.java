package com.horsecoder.common.whuTalent.core.flow.Memory.code;

import cc.eamon.open.flow.core.FlowEngine;
import cc.eamon.open.flow.core.stereotype.Flow;
import cc.eamon.open.flow.spring.FlowComponent;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.horsecoder.common.whuTalent.core.flow.Memory.store.MemoryStore;

import java.util.ArrayList;
import java.util.List;

/**
 * N5 多路检索（P2 版）：从 query_plan 读扩展关键词，检索指定 contextId 的记忆分区
 * （事实倒排 + 块 BM25 + 偏好）。检索更多事实（top-20）供 Resolve/Aggregate 处理。
 */
@FlowComponent
public class FlowCodeRetrieve {

    @Flow("FLOW_CODE_RETRIEVE")
    public void retrieve(String contextId, String queryPlanJson) {
        JSONObject plan = JSON.parseObject(queryPlanJson);
        List<String> terms = new ArrayList<>();
        if (plan != null) {
            JSONArray kw = plan.getJSONArray("expanded_keywords");
            if (kw != null) {
                for (int i = 0; i < kw.size(); i++) {
                    String k = kw.getString(i);
                    if (k != null && !k.isEmpty()) {
                        terms.add(k);
                    }
                }
            }
        }
        if (terms.isEmpty() && plan != null) {
            terms = MemoryStore.tokenize(plan.getString("question"));
        }
        // 按 operation 动态取候选量：聚合类（SUM/DIFF/DATE_DIFF）的证据分散，需要更多候选
        String operation = plan == null ? "PLAIN" : plan.getString("operation");
        int factK = isAggregation(operation) ? 50 : 20;
        JSONObject evidence = new JSONObject();
        evidence.put("facts", MemoryStore.searchFacts(contextId, terms, factK));
        evidence.put("prefs", MemoryStore.searchPreferences(contextId, terms, 10));
        evidence.put("chunks", MemoryStore.searchChunksBm25(contextId, terms, 5));
        FlowEngine.instance().register("evidence", evidence.toJSONString());
    }

    private boolean isAggregation(String op) {
        return "SUM".equals(op) || "DIFF".equals(op) || "DATE_DIFF".equals(op);
    }
}
