package com.horsecoder.common.whuTalent.core.flow.Memory.code;

import cc.eamon.open.flow.core.FlowEngine;
import cc.eamon.open.flow.core.stereotype.Flow;
import cc.eamon.open.flow.spring.FlowComponent;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * N4 查询扩展：对 QueryParse 的关键词做同义扩展，提高检索召回（确定性词表）。
 */
@FlowComponent
public class FlowCodeQueryExpand {

    private static final Map<String, String[]> SYN = new HashMap<>();

    static {
        SYN.put("job", new String[]{"work", "role", "position", "career"});
        SYN.put("work", new String[]{"job", "role", "position"});
        SYN.put("cat", new String[]{"kitten", "pet", "feline"});
        SYN.put("bike", new String[]{"bicycle", "cycling"});
        SYN.put("car", new String[]{"auto", "vehicle", "automobile"});
        SYN.put("clothes", new String[]{"clothing", "outfit", "garment"});
        SYN.put("return", new String[]{"exchange", "refund"});
        SYN.put("pick", new String[]{"collect", "retrieve"});
        SYN.put("therapist", new String[]{"counselor", "psychologist", "therapy"});
        SYN.put("train", new String[]{"rail", "subway", "metro"});
        SYN.put("taxi", new String[]{"cab", "uber", "ride"});
        SYN.put("workshop", new String[]{"seminar", "class", "session", "course"});
        SYN.put("art", new String[]{"painting", "gallery", "exhibit", "craft"});
        SYN.put("event", new String[]{"activity", "occasion", "gathering"});
    }

    @Flow("FLOW_CODE_QUERY_EXPAND")
    public void queryExpand(String queryPlanJson) {
        JSONObject plan = JSON.parseObject(queryPlanJson);
        if (plan == null) {
            plan = new JSONObject();
        }
        JSONArray keywords = plan.getJSONArray("keywords");
        Set<String> expanded = new HashSet<>();
        if (keywords != null) {
            for (int i = 0; i < keywords.size(); i++) {
                String k = keywords.getString(i);
                expanded.add(k);
                String[] syns = SYN.get(k);
                if (syns != null) {
                    expanded.addAll(Arrays.asList(syns));
                }
            }
        }
        plan.put("expanded_keywords", new JSONArray(new java.util.ArrayList<>(expanded)));
        FlowEngine.instance().register("query_plan", plan.toJSONString());
    }
}
