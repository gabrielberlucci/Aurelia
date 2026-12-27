package dev.aurelia.skills;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java bounded FIFO ring buffer tracking recent {@code host.*} invocations during a skill run,
 * plus a numbered {@code ±N} source-snippet extractor for structured {@code skill_failed} diagnostics.
 */
public final class SkillStepTrace {

    public static final int DEFAULT_SNIPPET_RADIUS = 3;
    private static final int MAX_STRING_PREVIEW = 160;

    private final int maxSteps;
    private final Deque<StepEntry> entries = new ArrayDeque<>();
    private int totalSteps = 0;

    public SkillStepTrace(int maxSteps) {
        this.maxSteps = Math.clamp(maxSteps, 10, 200);
    }

    public int totalSteps() {
        return totalSteps;
    }

    public int bufferedSteps() {
        return entries.size();
    }

    public void record(
            int tick,
            int luaLine,
            String call,
            Map<String, Object> args,
            boolean ok,
            int durationTicks,
            String summary,
            String error
    ) {
        totalSteps++;
        StepEntry entry = new StepEntry(
                totalSteps,
                tick,
                luaLine,
                call,
                compactMap(args),
                ok,
                Math.max(0, durationTicks),
                truncate(summary, MAX_STRING_PREVIEW),
                error != null && !error.isBlank() ? truncate(error, MAX_STRING_PREVIEW) : null
        );
        if (entries.size() >= maxSteps) {
            entries.removeFirst();
        }
        entries.addLast(entry);
    }

    public List<Map<String, Object>> toResponseList() {
        List<Map<String, Object>> out = new ArrayList<>(entries.size());
        for (StepEntry entry : entries) {
            out.add(entry.toMap());
        }
        return out;
    }

    /**
     * Extracts {@code ±radius} numbered lines of Lua source around {@code focusLine} (1-based).
     */
    public static List<Map<String, Object>> extractSourceSnippet(String source, int focusLine, int radius) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        String[] lines = source.split("\\r?\\n", -1);
        if (lines.length == 0) {
            return List.of();
        }
        int clampedFocus = focusLine >= 1 && focusLine <= lines.length ? focusLine : 1;
        int start = Math.max(1, clampedFocus - Math.max(0, radius));
        int end = Math.min(lines.length, clampedFocus + Math.max(0, radius));

        List<Map<String, Object>> snippet = new ArrayList<>(end - start + 1);
        for (int ln = start; ln <= end; ln++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("line", ln);
            row.put("current", ln == clampedFocus);
            row.put("text", lines[ln - 1]);
            snippet.add(row);
        }
        return snippet;
    }

    private static Map<String, Object> compactMap(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        int count = 0;
        for (Map.Entry<String, Object> e : raw.entrySet()) {
            if (count++ >= 12) {
                break;
            }
            Object val = e.getValue();
            if (val instanceof String s) {
                out.put(e.getKey(), truncate(s, MAX_STRING_PREVIEW));
            } else {
                out.put(e.getKey(), val);
            }
        }
        return out;
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...";
    }

    public record StepEntry(
            int step,
            int tick,
            int luaLine,
            String call,
            Map<String, Object> args,
            boolean ok,
            int durationTicks,
            String summary,
            String error
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("step", step);
            map.put("tick", tick);
            map.put("lua_line", luaLine);
            map.put("call", call);
            map.put("args", args);
            map.put("ok", ok);
            map.put("duration_ticks", durationTicks);
            map.put("summary", summary);
            if (error != null) {
                map.put("error", error);
            }
            return map;
        }
    }
}
