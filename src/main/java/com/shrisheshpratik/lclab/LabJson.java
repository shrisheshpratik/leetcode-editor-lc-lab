package com.shrisheshpratik.lclab;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;

/**
 * Small helpers for the loose value syntax used by the case editor:
 * proper JSON when it parses ({@code [1,2]}, {@code true}, {@code "a#b"}),
 * otherwise the raw text (so {@code ab#c} means the string {@code ab#c}).
 */
public final class LabJson {

    private LabJson() {
    }

    public static Object parseLoose(String text) {
        String trimmed = text == null ? "" : text.trim();
        if (StringUtils.isEmpty(trimmed)) {
            return null;
        }
        try {
            return JSON.parse(trimmed);
        } catch (Exception ignored) {
            // Bare words are treated as strings, but a value that clearly tries
            // to be JSON should not silently become a string.
            char first = trimmed.charAt(0);
            if (first == '[' || first == '{') {
                throw new IllegalArgumentException("Not valid JSON: " + trimmed);
            }
            return trimmed;
        }
    }

    public static String display(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String) {
            return (String) value;
        }
        return JSON.toJSONString(value);
    }

    /** "s = \"ab#c\", t = \"ad#c\"" for the table. */
    public static String describeInputs(JSONObject inputs) {
        if (inputs == null || inputs.isEmpty()) {
            return "";
        }
        if (inputs.containsKey("_positional")) {
            return display(inputs.get("_positional"));
        }
        StringBuilder builder = new StringBuilder();
        for (String key : inputs.keySet()) {
            if (builder.length() > 0) {
                builder.append(", ");
            }
            builder.append(key).append(" = ").append(display(inputs.get(key)));
        }
        return builder.toString();
    }

    public static JSONObject firstObject(JSONArray array) {
        if (array == null || array.isEmpty()) {
            return null;
        }
        return array.getJSONObject(0);
    }
}
