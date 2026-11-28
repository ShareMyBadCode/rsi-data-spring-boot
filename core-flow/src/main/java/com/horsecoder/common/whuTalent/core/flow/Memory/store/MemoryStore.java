package com.horsecoder.common.whuTalent.core.flow.Memory.store;

import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 记忆存储（全局单例，跨请求持久，按 contextId 分区）。
 *
 * 每个 context 一个独立分区（ContextMemory），互不污染：
 *   - 并发抽取不同 context 时，各写各的分区；
 *   - query 某 context 的题目时，只检索该 context 的分区，不串题。
 *
 * 为什么用 static 而不是 Spring Bean / FlowContext：
 *   FlowContextHolder 是 ThreadLocal（单次请求），release() 即清空；
 *   记忆要跨请求（写一次、多题复用），必须像 Initializer 一样常驻。
 */
public final class MemoryStore {

    // contextId -> 该 context 的记忆分区
    private static final Map<String, ContextMemory> CONTEXTS = new ConcurrentHashMap<>();

    private static final Set<String> STOP = new HashSet<>(Arrays.asList(
            "the", "a", "an", "of", "to", "in", "on", "for", "and", "or", "is", "are", "was", "were",
            "i", "my", "me", "you", "your", "it", "this", "that", "how", "what", "when", "which", "who",
            "do", "does", "did", "have", "has", "had", "can", "could", "would", "should", "with", "about",
            "from", "at", "as", "by", "be", "been", "being", "not", "no", "yes", "so", "just", "very", "then"));

    private MemoryStore() {
    }

    private static ContextMemory mem(String contextId) {
        return CONTEXTS.computeIfAbsent(contextId, k -> new ContextMemory());
    }

    // ---------------- 清空 ----------------

    public static void clear(String contextId) {
        CONTEXTS.remove(contextId);
    }

    public static void clearAll() {
        CONTEXTS.clear();
    }

    // ---------------- 写 ----------------

    public static void addChunk(String ctx, String chunk) {
        mem(ctx).addChunk(chunk);
    }

    public static void addFact(String ctx, JSONObject fact) {
        mem(ctx).addFact(fact);
    }

    public static void addPreference(String ctx, JSONObject pref) {
        mem(ctx).addPreference(pref);
    }

    public static void addSummary(String ctx, String sessionId, String summary) {
        mem(ctx).addSummary(sessionId, summary);
    }

    // ---------------- 读 ----------------

    public static List<JSONObject> searchFacts(String ctx, List<String> terms, int k) {
        return mem(ctx).searchFacts(terms, k);
    }

    public static List<String> searchChunksBm25(String ctx, List<String> terms, int k) {
        return mem(ctx).searchChunksBm25(terms, k);
    }

    public static List<JSONObject> getPreferences(String ctx) {
        return mem(ctx).getPreferences();
    }

    public static List<JSONObject> searchPreferences(String ctx, List<String> terms, int k) {
        return mem(ctx).searchPreferences(terms, k);
    }

    public static List<String> getChunks(String ctx) {
        return mem(ctx).getChunks();
    }

    public static int factCount(String ctx) {
        return mem(ctx).factCount();
    }

    public static int chunkCount(String ctx) {
        return mem(ctx).chunkCount();
    }

    // ---------------- 工具 ----------------

    public static List<String> tokenize(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        String[] parts = text.toLowerCase().split("[^a-z0-9$]+");
        for (String p : parts) {
            if (p.length() > 1 && !STOP.contains(p)) {
                out.add(p);
            }
        }
        return out;
    }

    private static String factToText(JSONObject f) {
        StringBuilder sb = new StringBuilder();
        append(sb, f.getString("entity"));
        append(sb, f.getString("attribute"));
        append(sb, f.getString("value"));
        append(sb, f.getString("sentence"));
        return sb.toString();
    }

    private static void append(StringBuilder sb, String s) {
        if (s != null && !s.isEmpty()) {
            sb.append(s).append(' ');
        }
    }

    /**
     * 单个 context 的记忆分区。写读分离（评测先全部 write，再 query），内部用普通结构即可。
     */
    static final class ContextMemory {
        private final List<JSONObject> factList = new ArrayList<>();
        private final List<JSONObject> preferenceList = new ArrayList<>();
        private final List<String> chunkList = new ArrayList<>();
        private final Map<String, String> summaryStore = new HashMap<>();
        private final Map<String, List<Integer>> invertedIndex = new HashMap<>();
        private final Map<String, Integer> df = new HashMap<>();
        private final List<Map<String, Integer>> chunkTermFreq = new ArrayList<>();
        private final List<Integer> chunkLen = new ArrayList<>();
        private double avgChunkLen = 0;

        void addChunk(String chunk) {
            chunkList.add(chunk);
            List<String> terms = MemoryStore.tokenize(chunk);
            Map<String, Integer> tf = new HashMap<>();
            for (String t : terms) {
                tf.merge(t, 1, Integer::sum);
            }
            chunkTermFreq.add(tf);
            chunkLen.add(terms.size());
            for (String t : tf.keySet()) {
                df.merge(t, 1, Integer::sum);
            }
            avgChunkLen = chunkList.isEmpty() ? 0 : (double) totalLen() / chunkList.size();
        }

        void addFact(JSONObject fact) {
            factList.add(fact);
            int idx = factList.size() - 1;
            for (String t : new HashSet<>(MemoryStore.tokenize(MemoryStore.factToText(fact)))) {
                invertedIndex.computeIfAbsent(t, k -> new ArrayList<>()).add(idx);
            }
        }

        void addPreference(JSONObject pref) {
            preferenceList.add(pref);
        }

        void addSummary(String sessionId, String summary) {
            summaryStore.put(sessionId, summary);
        }

        List<JSONObject> searchFacts(List<String> terms, int k) {
            Map<Integer, Double> score = new HashMap<>();
            for (String t : terms) {
                List<Integer> postings = invertedIndex.get(t);
                if (postings == null) {
                    continue;
                }
                for (int idx : postings) {
                    score.merge(idx, 1.0, Double::sum);
                }
            }
            List<Map.Entry<Integer, Double>> ranked = new ArrayList<>(score.entrySet());
            ranked.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
            List<JSONObject> out = new ArrayList<>();
            for (Map.Entry<Integer, Double> e : ranked) {
                if (out.size() >= k) {
                    break;
                }
                out.add(factList.get(e.getKey()));
            }
            return out;
        }

        List<String> searchChunksBm25(List<String> terms, int k) {
            double k1 = 1.5;
            double b = 0.75;
            List<double[]> scored = new ArrayList<>();
            for (int i = 0; i < chunkList.size(); i++) {
                Map<String, Integer> tf = chunkTermFreq.get(i);
                int len = chunkLen.get(i);
                double s = 0;
                for (String t : terms) {
                    int f = tf.getOrDefault(t, 0);
                    if (f == 0) {
                        continue;
                    }
                    int d = df.getOrDefault(t, 0);
                    double idf = Math.log(1 + (chunkList.size() - d + 0.5) / (d + 0.5));
                    double denom = f + k1 * (1 - b + b * len / Math.max(avgChunkLen, 1));
                    s += idf * (f * (k1 + 1)) / denom;
                }
                scored.add(new double[]{s, i});
            }
            scored.sort((x, y) -> Double.compare(y[0], x[0]));
            List<String> out = new ArrayList<>();
            for (double[] e : scored) {
                if (out.size() >= k) {
                    break;
                }
                out.add(chunkList.get((int) e[1]));
            }
            return out;
        }

        List<JSONObject> getPreferences() {
            return preferenceList;
        }

        /** 按检索词与偏好 topic+statement+sentence 的词交集匹配，取 top-k */
        List<JSONObject> searchPreferences(List<String> terms, int k) {
            List<double[]> scored = new ArrayList<>();
            for (int i = 0; i < preferenceList.size(); i++) {
                Set<String> toks = new HashSet<>(MemoryStore.tokenize(prefText(preferenceList.get(i))));
                double s = 0;
                for (String t : new HashSet<>(terms)) {
                    if (toks.contains(t)) {
                        s += 1.0;
                    }
                }
                if (s > 0) {
                    scored.add(new double[]{s, i});
                }
            }
            scored.sort((x, y) -> Double.compare(y[0], x[0]));
            List<JSONObject> out = new ArrayList<>();
            for (double[] e : scored) {
                if (out.size() >= k) {
                    break;
                }
                out.add(preferenceList.get((int) e[1]));
            }
            return out;
        }

        private String prefText(JSONObject p) {
            StringBuilder sb = new StringBuilder();
            append(sb, p.getString("topic"));
            append(sb, p.getString("statement"));
            append(sb, p.getString("sentence"));
            return sb.toString();
        }

        List<String> getChunks() {
            return chunkList;
        }

        int factCount() {
            return factList.size();
        }

        int chunkCount() {
            return chunkList.size();
        }

        private int totalLen() {
            int s = 0;
            for (int l : chunkLen) {
                s += l;
            }
            return s;
        }
    }
}
