package com.horsecoder.common.whuTalent.core.flow.Memory.code;

import cc.eamon.open.flow.core.FlowEngine;
import cc.eamon.open.flow.core.stereotype.Flow;
import cc.eamon.open.flow.spring.FlowComponent;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.horsecoder.common.whuTalent.core.flow.Memory.client.LlmClient;
import com.horsecoder.common.whuTalent.core.flow.Memory.store.MemoryStore;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * N1 事实+偏好抽取（批量 + 并发 + 缓存 + 分区版）。
 *
 * - contextId 分区：抽取结果写入该 context 的记忆分区，防止不同 context 串题。
 * - 并发抽取：一个 context 的多个批用线程池并行调 LLM，总耗时≈单批耗时（而非批数×单批）。
 * - 缓存：结果按 contextId 落盘（{cacheDir}/ctx-{contextId}.json），再次评测读缓存。
 * - 规则兜底：LLM 未配置或 llm.extract=false 时，逐块抽数字。
 */
@FlowComponent
public class FlowCodeFactExtract {

    private static final Pattern NUM = Pattern.compile("\\$?\\d+(\\.\\d+)?");
    private static final int BATCH_SIZE = 8;
    private static final int PARALLELISM = 6;   // 并发批数
    private static final String CACHE_DIR = System.getProperty("llm.cache.dir", "./memory-cache");
    // 抽取是否用 LLM（默认开：规则抽取修不了题；关：-Dllm.extract=false）
    private static final boolean LLM_EXTRACT = "true".equalsIgnoreCase(System.getProperty("llm.extract", "true"));

    @Flow("FLOW_CODE_FACT_EXTRACT")
    public void factExtract(String contextId, String chunksJson) {
        JSONArray chunkArr = JSON.parseArray(chunksJson);
        addChunks(contextId, chunkArr);
        JSONArray facts = extractAll(contextId, chunkArr);
        FlowEngine.instance().register("facts", facts.toJSONString());
    }

    private void addChunks(String contextId, JSONArray chunkArr) {
        if (chunkArr == null) {
            return;
        }
        for (int i = 0; i < chunkArr.size(); i++) {
            String c = chunkArr.getString(i);
            if (c != null && !c.isEmpty()) {
                MemoryStore.addChunk(contextId, c);
            }
        }
    }

    private JSONArray extractAll(String contextId, JSONArray chunkArr) {
        if (!LlmClient.isConfigured() || !LLM_EXTRACT) {
            JSONArray out = new JSONArray();
            if (chunkArr != null) {
                for (int i = 0; i < chunkArr.size(); i++) {
                    out.addAll(extractByRule(chunkArr.getString(i)));
                }
            }
            return out;
        }
        String key = "ctx-" + contextId;
        JSONArray cached = loadCache(key);
        if (cached != null) {
            return cached;
        }

        // 构造各批文本
        List<String> batchTexts = new ArrayList<>();
        if (chunkArr != null) {
            for (int i = 0; i < chunkArr.size(); i += BATCH_SIZE) {
                int end = Math.min(i + BATCH_SIZE, chunkArr.size());
                StringBuilder sb = new StringBuilder();
                for (int j = i; j < end; j++) {
                    sb.append('[').append(j).append("]\n").append(chunkArr.getString(j)).append("\n\n");
                }
                batchTexts.add(sb.toString());
            }
        }

        // 并发抽取
        JSONArray all = new JSONArray();
        int nThreads = Math.min(PARALLELISM, Math.max(1, batchTexts.size()));
        ExecutorService pool = Executors.newFixedThreadPool(nThreads);
        List<Future<JSONArray>> futures = new ArrayList<>();
        for (String bt : batchTexts) {
            futures.add(pool.submit(() -> extractWithLlm(bt)));
        }
        for (Future<JSONArray> f : futures) {
            try {
                JSONArray part = f.get(300, TimeUnit.SECONDS);
                if (part != null) {
                    all.addAll(part);
                }
            } catch (Exception e) {
                System.err.println("[FactExtract] batch failed: " + e.getMessage());
            }
        }
        pool.shutdown();
        saveCache(key, all);
        return all;
    }

    /** 规则层（确定性兜底）：抽含数字的句子为一条数值事实 */
    private JSONArray extractByRule(String chunk) {
        JSONArray out = new JSONArray();
        if (chunk == null) {
            return out;
        }
        String[] sentences = chunk.split("(?<=[.!?])\\s+");
        for (String s : sentences) {
            Matcher m = NUM.matcher(s);
            while (m.find()) {
                JSONObject f = new JSONObject();
                f.put("type", "fact");
                f.put("entity", "user");
                f.put("attribute", "numeric");
                f.put("value", m.group());
                f.put("value_type", "number");
                f.put("time", "");
                f.put("sentence", s.trim());
                out.add(f);
            }
        }
        return out;
    }

    /** LLM 层（批量）：一次抽一批块；失败返回 null */
    private JSONArray extractWithLlm(String batchText) {
        if (!LlmClient.isConfigured()) {
            return null;
        }
        String system = "你是记忆信息抽取器。输入是若干编号的对话片段（[编号]开头），来自用户与助手的长期聊天记录。"
                + "从对话中抽取两类信息，只输出一个 JSON 数组、不要任何解释："
                + "(a) 事实 fact {\"type\":\"fact\",\"entity\":\"\",\"attribute\":\"\",\"value\":\"\","
                + "\"value_type\":\"number|date|text\",\"time\":\"\",\"sentence\":\"\"}；"
                + "(b) 偏好 pref {\"type\":\"pref\",\"topic\":\"\",\"statement\":\"\",\"polarity\":\"+\",\"sentence\":\"\"}。"
                + "抽取规则（必须遵守）："
                + "1. 聊天时间戳与格式标记（如 Chat Time 开头的行、片段编号）不是对话内容，不要作为事实/偏好抽取；它们只可用于推断事件的 time 字段。"
                + "2. 同一属性可能有新旧多个值（用户后来说的话可能更新了之前的信息），新旧值都要抽取，time 标注各自的时间。"
                + "3. 每条输出必须有 value（明确的数量/金额/日期/实体名/事实内容）；一句话里没有可抽的值就不输出。"
                + "4. time 填事件发生的时间（如 2023-03-15）；不知道事件时间就留空，不要填聊天时间戳。"
                + "5. value 保持原句中的表述（含数字和单位），不要改写。";
        String resp = LlmClient.chat(system, batchText);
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
            JSONArray arr = JSON.parseArray(cleaned.trim());
            return arr != null ? arr : null;
        } catch (Exception e) {
            return null;
        }
    }

    private JSONArray loadCache(String key) {
        try {
            File f = new File(CACHE_DIR, key + ".json");
            if (!f.exists()) {
                return null;
            }
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            JSONArray arr = JSON.parseArray(s);
            System.out.println("[FactExtract] cache hit: " + key);
            return arr;
        } catch (Exception e) {
            return null;
        }
    }

    private void saveCache(String key, JSONArray facts) {
        try {
            File dir = new File(CACHE_DIR);
            if (!dir.exists() && !dir.mkdirs()) {
                return;
            }
            File f = new File(dir, key + ".json");
            Files.write(f.toPath(), facts.toJSONString().getBytes(StandardCharsets.UTF_8));
            System.out.println("[FactExtract] cache saved: " + key + " (" + facts.size() + " items)");
        } catch (Exception e) {
            System.err.println("[FactExtract] cache save failed: " + e.getMessage());
        }
    }
}
