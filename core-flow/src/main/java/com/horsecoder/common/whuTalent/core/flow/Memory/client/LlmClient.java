package com.horsecoder.common.whuTalent.core.flow.Memory.client;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.net.Proxy;
import java.util.concurrent.TimeUnit;

/**
 * LLM 客户端（OpenAI 兼容 chat/completions，OkHttp 直连，绕过系统代理）。
 *
 * 配置（系统属性 > 环境变量 > 默认值）：
 *   -Dllm.enabled=false      关闭 LLM（FactExtract/Answer 回退到规则/模板，用于先验证引擎管道）
 *   -Dllm.base.url / LLM_BASE_URL     例如 https://uniapi.thingo.com.cn/v1
 *   -Dllm.api.key / LLM_API_KEY
 *   -Dllm.model   / LLM_MODEL         默认 qwen3.5-plus
 */
public final class LlmClient {

    private static final boolean ENABLED = !"false".equalsIgnoreCase(prop("llm.enabled", "LLM_ENABLED", "true"));
    private static final String BASE_URL = prop("llm.base.url", "LLM_BASE_URL", "https://uniapi.thingo.com.cn/v1");
    private static final String API_KEY = prop("llm.api.key", "LLM_API_KEY", "sk-PITCV0jSnXjWLzN1tm2sJ42Ypo2ACBDamrHPe6gK4B6oWu2Z");
    private static final String MODEL = prop("llm.model", "LLM_MODEL", "qwen3.5-plus");

    private LlmClient() {
    }

    public static boolean isConfigured() {
        return ENABLED && !BASE_URL.isEmpty() && !API_KEY.isEmpty();
    }

    /** 一次对话，返回文本；失败/未配置返回 null */
    public static String chat(String system, String user) {
        if (!isConfigured()) {
            return null;
        }
        long t0 = System.currentTimeMillis();
        System.out.println("[LlmClient] calling model=" + MODEL + " ...");
        try {
            OkHttpClient client = new OkHttpClient.Builder()
                    .connectTimeout(30, TimeUnit.SECONDS)
                    .readTimeout(300, TimeUnit.SECONDS)
                    .proxy(Proxy.NO_PROXY)   // 绕过系统代理
                    .build();

            JSONObject body = new JSONObject();
            body.put("model", MODEL);
            body.put("temperature", 0.0);
            JSONArray messages = new JSONArray();
            messages.add(msg("system", system));
            messages.add(msg("user", user));
            body.put("messages", messages);

            String url = BASE_URL.endsWith("/")
                    ? BASE_URL + "chat/completions"
                    : BASE_URL + "/chat/completions";
            RequestBody rb = RequestBody.create(MediaType.parse("application/json"), body.toJSONString());
            Request req = new Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "Bearer " + API_KEY)
                    .post(rb)
                    .build();

            try (Response resp = client.newCall(req).execute()) {
                if (resp.body() == null) {
                    return null;
                }
                String s = resp.body().string();
                if (!resp.isSuccessful()) {
                    int cut = Math.min(300, s.length());
                    System.err.println("[LlmClient] HTTP " + resp.code() + " in "
                            + (System.currentTimeMillis() - t0) + "ms: " + s.substring(0, cut));
                    return null;
                }
                JSONObject j = JSON.parseObject(s);
                JSONArray choices = j.getJSONArray("choices");
                if (choices == null || choices.isEmpty()) {
                    return null;
                }
                JSONObject message = choices.getJSONObject(0).getJSONObject("message");
                String content = message == null ? null : message.getString("content");
                System.out.println("[LlmClient] done in " + (System.currentTimeMillis() - t0) + "ms");
                return content;
            }
        } catch (Exception e) {
            System.err.println("[LlmClient] error after " + (System.currentTimeMillis() - t0) + "ms: " + e.getMessage());
            return null;
        }
    }

    private static JSONObject msg(String role, String content) {
        JSONObject m = new JSONObject();
        m.put("role", role);
        m.put("content", content);
        return m;
    }

    private static String prop(String sysKey, String envKey, String def) {
        String v = System.getProperty(sysKey);
        if (v != null && !v.isEmpty()) {
            return v;
        }
        v = System.getenv(envKey);
        if (v != null && !v.isEmpty()) {
            return v;
        }
        return def;
    }
}
