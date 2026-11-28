package com.horsecoder.common.whuTalent.core.flow.Run.code;

import cc.eamon.open.flow.config.constants.FlowConstants;
import cc.eamon.open.flow.core.FlowEngine;
import cc.eamon.open.flow.core.stereotype.Flow;
import cc.eamon.open.flow.spring.FlowComponent;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.horsecoder.common.whuTalent.core.flow.Memory.code.FlowCodeAggregate;
import com.horsecoder.common.whuTalent.core.flow.Memory.code.FlowCodeAnswer;
import com.horsecoder.common.whuTalent.core.flow.Memory.code.FlowCodeFactExtract;
import com.horsecoder.common.whuTalent.core.flow.Memory.code.FlowCodeMemoryWrite;
import com.horsecoder.common.whuTalent.core.flow.Memory.code.FlowCodeQueryExpand;
import com.horsecoder.common.whuTalent.core.flow.Memory.code.FlowCodeQueryParse;
import com.horsecoder.common.whuTalent.core.flow.Memory.code.FlowCodeResolve;
import com.horsecoder.common.whuTalent.core.flow.Memory.code.FlowCodeRetrieve;
import com.horsecoder.common.whuTalent.core.flow.Memory.code.FlowCodeSemanticFilter;
import com.horsecoder.common.whuTalent.core.flow.Memory.store.MemoryStore;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Run (button trigger) — structure-driven interpreter.
 *
 * The frontend sends the canvas structure JSON which carries:
 *   - qid / contextId / question : the question to run (data rides in structure, option B);
 *   - elements / links           : the orchestration graph (which nodes, in what order).
 *
 * This node TOPOLOGICALLY SORTS the graph and executes each node in order by
 * directly invoking the stateless Memory node methods (new Xxx().method()).
 * The write pipeline (FactExtract -> MemoryWrite) is shared and executed once
 * per context via ensureMemoryWritten (guarded by MemoryStore.factCount).
 *
 * @com.horsecoder.common.whuTalent.flowTesting.core/FLOW_RUN
 * <p>
 * Author: horsecoder
 * Email: eamon@horsecoder.com
 */
@FlowComponent
public class FlowCodeRun {

    /** Default read pipeline (fallback when structure carries no graph). */
    private static final List<String> DEFAULT_READ_PIPELINE = Arrays.asList(
            "FLOW_CODE_QUERY_PARSE",
            "FLOW_CODE_QUERY_EXPAND",
            "FLOW_CODE_RETRIEVE",
            "FLOW_CODE_RESOLVE",
            "FLOW_CODE_SEMANTIC_FILTER",
            "FLOW_CODE_AGGREGATE",
            "FLOW_CODE_ANSWER");

    @Flow("FLOW_CODE_RUN")
    public void flowCodeRun(String structure) {
        FlowEngine engine = FlowEngine.instance();
        JSONObject row = new JSONObject();
        try {
            JSONObject s = JSON.parseObject(structure);
            if (s == null) {
                s = new JSONObject();
            }
            String qid = s.getString("qid");
            String contextId = s.getString("contextId");
            String question = s.getString("question");

            engine.register(FlowConstants.SCOPE_DEFAULT, "contextId", contextId);
            engine.register(FlowConstants.SCOPE_DEFAULT, "question", question);

            // 1) shared write pipeline, once per context (FactExtract cache hit => fast).
            ensureMemoryWritten(engine, contextId);

            // 2) read pipeline: topological order of the canvas graph.
            List<String> refs = readPipelineRefs(s);
            for (String ref : refs) {
                execute(engine, ref);
            }

            Object ans = engine.retrieve(FlowConstants.SCOPE_DEFAULT, "answer");
            row.put("qid", qid);
            row.put("contextId", contextId);
            row.put("question", question);
            row.put("answer", ans == null ? null : String.valueOf(ans));
        } catch (Exception e) {
            row.put("error", String.valueOf(e.getMessage()));
            System.err.println("[FlowCodeRun] error: " + e);
            e.printStackTrace();
        }
        engine.register(FlowConstants.SCOPE_DEFAULT, "result", row.toJSONString());
    }

    /** Write pipeline: FactExtract -> MemoryWrite, guarded by factCount. */
    private void ensureMemoryWritten(FlowEngine engine, String contextId) {
        if (contextId == null || contextId.isEmpty()) {
            return;
        }
        if (MemoryStore.factCount(contextId) > 0) {
            return;
        }
        String chunksJson = readChunks(contextId);
        if (chunksJson == null) {
            System.err.println("[FlowCodeRun] chunks not found for context " + contextId);
            return;
        }
        new FlowCodeFactExtract().factExtract(contextId, chunksJson);
        String facts = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "facts"));
        new FlowCodeMemoryWrite().memoryWrite(contextId, facts);
        System.out.println("[FlowCodeRun] memory written for " + contextId
                + ", facts=" + MemoryStore.factCount(contextId));
    }

    /** Resolve the ordered node references from the canvas graph; fallback to default pipeline. */
    private List<String> readPipelineRefs(JSONObject s) {
        List<String> refs = topoReferences(s);
        if (refs.isEmpty()) {
            return DEFAULT_READ_PIPELINE;
        }
        return refs;
    }

    /** Kahn topological sort over elements/links; maps each element id to its skill.reference. */
    private List<String> topoReferences(JSONObject s) {
        JSONArray elements = s.getJSONArray("elements");
        JSONArray links = s.getJSONArray("links");
        if (elements == null || elements.isEmpty()) {
            return new ArrayList<>();
        }
        Map<String, String> idRef = new HashMap<>();
        for (int i = 0; i < elements.size(); i++) {
            JSONObject el = elements.getJSONObject(i);
            if (el == null) {
                continue;
            }
            String id = el.getString("id");
            String ref = extractReference(el);
            if (id != null && ref != null) {
                idRef.put(id, ref);
            }
        }
        Map<String, Set<String>> out = new HashMap<>();
        Map<String, Integer> indeg = new HashMap<>();
        for (String id : idRef.keySet()) {
            out.put(id, new HashSet<String>());
            indeg.put(id, 0);
        }
        if (links != null) {
            for (int i = 0; i < links.size(); i++) {
                JSONObject l = links.getJSONObject(i);
                if (l == null) {
                    continue;
                }
                String from = l.getString("fromElementId");
                String to = l.getString("toElementId");
                if (from != null && to != null && idRef.containsKey(from) && idRef.containsKey(to)) {
                    if (out.get(from).add(to)) {
                        indeg.put(to, indeg.get(to) + 1);
                    }
                }
            }
        }
        List<String> ready = new ArrayList<>();
        for (Map.Entry<String, Integer> e : indeg.entrySet()) {
            if (e.getValue() == 0) {
                ready.add(e.getKey());
            }
        }
        ready.sort(String::compareTo);
        List<String> order = new ArrayList<>();
        while (!ready.isEmpty()) {
            String id = ready.remove(0);
            order.add(id);
            for (String nxt : out.get(id)) {
                int d = indeg.get(nxt) - 1;
                indeg.put(nxt, d);
                if (d == 0) {
                    ready.add(nxt);
                    ready.sort(String::compareTo);
                }
            }
        }
        List<String> refs = new ArrayList<>();
        for (String id : order) {
            refs.add(idRef.get(id));
        }
        return refs;
    }

    /** Pull the backend @Flow reference from an element's pendant.data.detail.skill. */
    private String extractReference(JSONObject el) {
        try {
            return el.getJSONObject("pendant")
                    .getJSONObject("data")
                    .getJSONObject("detail")
                    .getJSONObject("skill")
                    .getString("reference");
        } catch (Exception e) {
            return null;
        }
    }

    /** Execute one node by its reference, reading inputs from the shared scope. */
    private void execute(FlowEngine engine, String ref) {
        if (ref == null) {
            return;
        }
        switch (ref) {
            case "FLOW_CODE_FACT_EXTRACT": {
                String ctx = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "contextId"));
                String chunks = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "chunks"));
                new FlowCodeFactExtract().factExtract(ctx, chunks);
                break;
            }
            case "FLOW_CODE_MEMORY_WRITE": {
                String ctx = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "contextId"));
                String facts = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "facts"));
                new FlowCodeMemoryWrite().memoryWrite(ctx, facts);
                break;
            }
            case "FLOW_CODE_QUERY_PARSE": {
                String q = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "question"));
                new FlowCodeQueryParse().queryParse(q);
                break;
            }
            case "FLOW_CODE_QUERY_EXPAND": {
                String plan = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "query_plan"));
                new FlowCodeQueryExpand().queryExpand(plan);
                break;
            }
            case "FLOW_CODE_RETRIEVE": {
                String ctx = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "contextId"));
                String plan = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "query_plan"));
                new FlowCodeRetrieve().retrieve(ctx, plan);
                break;
            }
            case "FLOW_CODE_RESOLVE": {
                String ev = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "evidence"));
                new FlowCodeResolve().resolve(ev);
                break;
            }
            case "FLOW_CODE_SEMANTIC_FILTER": {
                String plan = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "query_plan"));
                String ev = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "evidence"));
                new FlowCodeSemanticFilter().semanticFilter(plan, ev);
                break;
            }
            case "FLOW_CODE_AGGREGATE": {
                String plan = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "query_plan"));
                String filtered = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "filtered_result"));
                new FlowCodeAggregate().aggregate(plan, filtered);
                break;
            }
            case "FLOW_CODE_ANSWER": {
                String ev = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "evidence"));
                String computed = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "computed_result"));
                String q = str(engine.retrieve(FlowConstants.SCOPE_DEFAULT, "question"));
                new FlowCodeAnswer().answer(ev, computed, q);
                break;
            }
            default:
                System.err.println("[FlowCodeRun] unknown reference: " + ref);
        }
    }

    /** Read pre-chunked context from classpath (workdir-independent). */
    private String readChunks(String contextId) {
        String path = "/memory-demo/chunks_" + contextId + ".json";
        try (InputStream in = FlowCodeRun.class.getResourceAsStream(path)) {
            if (in == null) {
                System.err.println("[FlowCodeRun] missing classpath chunks: " + path);
                return null;
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                char[] buf = new char[8192];
                int n;
                while ((n = br.read(buf)) != -1) {
                    sb.append(buf, 0, n);
                }
            }
            return sb.toString();
        } catch (IOException e) {
            System.err.println("[FlowCodeRun] read chunks failed: " + e.getMessage());
            return null;
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
