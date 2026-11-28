package com.horsecoder.common.whuTalent.core.flow.Memory.code;

import cc.eamon.open.flow.core.FlowEngine;
import cc.eamon.open.flow.core.stereotype.Flow;
import cc.eamon.open.flow.spring.FlowComponent;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * N7 确定性计算：只对"语义筛选后"的数值列表做纯 Java 算术。
 * 输入 query_plan（operation）+ filtered_result（values 字符串数组），输出 computed_result。
 * 职责：LLM 已把相关数值挑出来（语义），这里只负责算（算术）。
 */
@FlowComponent
public class FlowCodeAggregate {

    private static final Pattern NUM = Pattern.compile("-?\\$?\\d+(\\.\\d+)?");
    private static final Pattern DATE = Pattern.compile("(\\d{4})[/-](\\d{1,2})[/-](\\d{1,2})");

    @Flow("FLOW_CODE_AGGREGATE")
    public void aggregate(String queryPlanJson, String filteredResultJson) {
        JSONObject plan = JSON.parseObject(queryPlanJson);
        JSONObject filtered = JSON.parseObject(filteredResultJson);
        String op = plan == null ? "PLAIN" : plan.getString("operation");
        JSONObject result = compute(op, filtered);
        FlowEngine.instance().register("computed_result", result.toJSONString());
    }

    private JSONObject compute(String op, JSONObject filtered) {
        JSONArray values = filtered == null ? null : filtered.getJSONArray("values");
        if (values == null) {
            values = new JSONArray();
        }
        JSONObject result = new JSONObject();
        result.put("operation", op);
        try {
            switch (op == null ? "PLAIN" : op) {
                case "COUNT":
                    result.put("value", countDistinct(values));
                    break;
                case "SUM": {
                    double s = sumNumbers(values);
                    result.put("value", Double.isNaN(s) ? null : s);
                    break;
                }
                case "DIFF": {
                    double d = diffNumbers(values);
                    result.put("value", Double.isNaN(d) ? null : d);
                    break;
                }
                case "DATE_DIFF": {
                    long d = dateDiffDays(values);
                    result.put("value", d == Long.MIN_VALUE ? null : d);
                    break;
                }
                default:
                    result.put("value", null);
            }
        } catch (Exception e) {
            result.put("value", null);
        }
        return result;
    }

    private int countDistinct(JSONArray values) {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < values.size(); i++) {
            String v = values.getString(i);
            if (v != null && !v.isEmpty()) {
                seen.add(v);
            }
        }
        return seen.size();
    }

    private double sumNumbers(JSONArray values) {
        double s = 0;
        int n = 0;
        for (int i = 0; i < values.size(); i++) {
            double v = parseNumber(values.getString(i));
            if (!Double.isNaN(v)) {
                s += v;
                n++;
            }
        }
        return n == 0 ? Double.NaN : s;
    }

    private double diffNumbers(JSONArray values) {
        double[] nums = new double[2];
        int n = 0;
        for (int i = 0; i < values.size() && n < 2; i++) {
            double v = parseNumber(values.getString(i));
            if (!Double.isNaN(v)) {
                boolean dup = false;
                for (int k = 0; k < n; k++) {
                    if (nums[k] == v) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    nums[n++] = v;
                }
            }
        }
        if (n < 2) {
            return Double.NaN;
        }
        return Math.abs(nums[0] - nums[1]);
    }

    private long dateDiffDays(JSONArray values) {
        LocalDate[] dates = new LocalDate[2];
        int n = 0;
        for (int i = 0; i < values.size() && n < 2; i++) {
            LocalDate d = parseDate(values.getString(i));
            if (d != null) {
                boolean dup = false;
                for (int k = 0; k < n; k++) {
                    if (dates[k].equals(d)) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    dates[n++] = d;
                }
            }
        }
        if (n < 2) {
            return Long.MIN_VALUE;
        }
        return Math.abs(ChronoUnit.DAYS.between(dates[0], dates[1]));
    }

    private double parseNumber(String s) {
        if (s == null) {
            return Double.NaN;
        }
        Matcher m = NUM.matcher(s);
        if (m.find()) {
            return Double.parseDouble(m.group().replace("$", ""));
        }
        return Double.NaN;
    }

    private LocalDate parseDate(String s) {
        if (s == null) {
            return null;
        }
        Matcher m = DATE.matcher(s);
        if (m.find()) {
            try {
                int y = Integer.parseInt(m.group(1));
                int mo = Integer.parseInt(m.group(2));
                int d = Integer.parseInt(m.group(3));
                return LocalDate.of(y, mo, d);
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }
}
