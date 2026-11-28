package com.horsecoder.common.whuTalent.core.flow.Memory.code;

import cc.eamon.open.flow.core.FlowEngine;
import cc.eamon.open.flow.core.stereotype.Flow;
import cc.eamon.open.flow.spring.FlowComponent;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.horsecoder.common.whuTalent.core.flow.Memory.store.MemoryStore;

/**
 * N2 记忆写入（分区版）：把抽取结果写进指定 contextId 的记忆分区（事实表 / 偏好库），并维护倒排索引。
 */
@FlowComponent
public class FlowCodeMemoryWrite {

    @Flow("FLOW_CODE_MEMORY_WRITE")
    public void memoryWrite(String contextId, String factsJson) {
        JSONArray facts = JSON.parseArray(factsJson);
        int factN = 0;
        int prefN = 0;
        if (facts != null) {
            for (int i = 0; i < facts.size(); i++) {
                JSONObject f = facts.getJSONObject(i);
                if (f == null) {
                    continue;
                }
                if ("pref".equals(f.getString("type"))) {
                    MemoryStore.addPreference(contextId, f);
                    prefN++;
                } else {
                    MemoryStore.addFact(contextId, f);
                    factN++;
                }
            }
        }
        JSONObject r = new JSONObject();
        r.put("fact_count", factN);
        r.put("pref_count", prefN);
        FlowEngine.instance().register("write_result", r.toJSONString());
    }
}
