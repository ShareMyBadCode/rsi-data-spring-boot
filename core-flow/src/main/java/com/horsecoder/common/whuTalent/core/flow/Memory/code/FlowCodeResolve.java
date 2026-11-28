package com.horsecoder.common.whuTalent.core.flow.Memory.code;

import cc.eamon.open.flow.core.FlowEngine;
import cc.eamon.open.flow.core.stereotype.Flow;
import cc.eamon.open.flow.spring.FlowComponent;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * N6 冲突裁决：对检索到的事实做"新旧值"裁决——同 entity+attribute 的多条事实，
 * 按 time 排序取最新一条，消除旧值干扰。
 */
@FlowComponent
public class FlowCodeResolve {

    @Flow("FLOW_CODE_RESOLVE")
    public void resolve(String evidenceJson) {
        JSONObject evidence = JSON.parseObject(evidenceJson);
        if (evidence == null) {
            evidence = new JSONObject();
        }
        JSONArray facts = evidence.getJSONArray("facts");
        evidence.put("resolved_facts", resolveFacts(facts));
        FlowEngine.instance().register("evidence", evidence.toJSONString());
    }

    private JSONArray resolveFacts(JSONArray facts) {
        Map<String, JSONObject> latest = new LinkedHashMap<>();
        if (facts != null) {
            for (int i = 0; i < facts.size(); i++) {
                JSONObject f = facts.getJSONObject(i);
                if (f == null) {
                    continue;
                }
                String key = f.getString("entity") + "|" + f.getString("attribute");
                JSONObject prev = latest.get(key);
                if (prev == null || isNewer(f, prev)) {
                    latest.put(key, f);
                }
            }
        }
        JSONArray out = new JSONArray();
        out.addAll(latest.values());
        return out;
    }

    private boolean isNewer(JSONObject a, JSONObject b) {
        String ta = a.getString("time");
        String tb = b.getString("time");
        if (ta == null || ta.isEmpty()) {
            return false;
        }
        if (tb == null || tb.isEmpty()) {
            return true;
        }
        return ta.compareTo(tb) > 0;
    }
}
