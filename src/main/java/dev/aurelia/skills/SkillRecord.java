package dev.aurelia.skills;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.aurelia.bridge.ErrorHintPolicy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java immutable DTOs for the Aurelia Lua/Cobalt skill library, static validation,
 * execution configuration, and structured failure diagnostics.
 */
public final class SkillRecord {

    private SkillRecord() {
    }

    public record StoredSkill(
            String skillId,
            String modId,
            String modVersion,
            String title,
            String description,
            String source,
            String contentHash,
            List<String> tags,
            JsonObject paramsSchema,
            String createdAt,
            String updatedAt,
            LastRunSummary lastRun
    ) {
        public Map<String, Object> toResponseMap(boolean includeSource, boolean compatible) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("skill_id", skillId);
            map.put("mod_id", modId);
            map.put("mod_version", modVersion);
            map.put("compatible", compatible);
            map.put("title", title);
            map.put("description", description);
            map.put("content_hash", contentHash);
            map.put("source_bytes", source != null ? source.getBytes(java.nio.charset.StandardCharsets.UTF_8).length : 0);
            map.put("tags", tags != null ? tags : List.of());
            map.put("params_schema", paramsSchema != null ? LuaJsonCodec.jsonElementToJava(paramsSchema) : null);
            map.put("created_at", createdAt);
            map.put("updated_at", updatedAt);
            map.put("last_run", lastRun != null ? lastRun.toResponseMap() : null);
            if (includeSource) {
                map.put("source", source);
            }
            return map;
        }
    }

    public record LastRunSummary(
            String runId,
            String status,
            String finishedAt,
            String summaryOrError,
            int ticks,
            long instructions,
            FailureDiagnostics lastDiagnostics
    ) {
        public Map<String, Object> toResponseMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("run_id", runId);
            map.put("status", status);
            map.put("finished_at", finishedAt);
            map.put("summary_or_error", summaryOrError);
            map.put("ticks", ticks);
            map.put("instructions", instructions);
            if (lastDiagnostics != null) {
                map.put("diagnostics", lastDiagnostics.toResponseMap());
            }
            return map;
        }
    }

    public record ValidationIssue(
            String code,
            String message,
            int line,
            String severity
    ) {
        public Map<String, Object> toResponseMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("code", code);
            map.put("message", message);
            map.put("line", line);
            map.put("severity", severity);
            return map;
        }
    }

    public record ValidationResult(
            boolean ok,
            List<ValidationIssue> errors,
            List<ValidationIssue> warnings,
            int sourceBytes,
            int lineCount
    ) {
        public Map<String, Object> toResponseMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("ok", ok);
            map.put("source_bytes", sourceBytes);
            map.put("line_count", lineCount);
            List<Map<String, Object>> errMaps = new ArrayList<>(errors.size());
            for (ValidationIssue issue : errors) {
                errMaps.add(issue.toResponseMap());
            }
            List<Map<String, Object>> warnMaps = new ArrayList<>(warnings.size());
            for (ValidationIssue issue : warnings) {
                warnMaps.add(issue.toResponseMap());
            }
            map.put("validation_errors", errMaps);
            map.put("warnings", warnMaps);
            return map;
        }
    }

    public record FailureDiagnostics(
            String errorCode,
            String errorMessage,
            int luaLine,
            String stackTrace,
            List<Map<String, Object>> sourceSnippet,
            List<Map<String, Object>> stepTrace,
            Map<String, Object> environmentDiagnostics
    ) {
        public Map<String, Object> toResponseMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("error_code", errorCode);
            map.put("error_message", errorMessage);
            map.put("lua_line", luaLine);
            map.put("stack_trace", stackTrace);
            map.put("source_snippet", sourceSnippet != null ? sourceSnippet : List.of());
            map.put("step_trace", stepTrace != null ? stepTrace : List.of());
            map.put("environment_diagnostics", environmentDiagnostics != null ? environmentDiagnostics : Map.of());
            map.put("hint", ErrorHintPolicy.hintFor(errorCode));
            return map;
        }
    }

    public record SkillRunConfig(
            int instructionsPerTick,
            long maxTotalInstructions,
            int defaultMaxTicks,
            int maxTraceSteps,
            int maxChatMessagesPerRun
    ) {
        public static SkillRunConfig defaults() {
            return new SkillRunConfig(50_000, 20_000_000L, 6_000, 50, 10);
        }

        public SkillRunConfig clamped() {
            return new SkillRunConfig(
                    Math.clamp(instructionsPerTick, 1_000, 500_000),
                    Math.clamp(maxTotalInstructions, 10_000L, 500_000_000L),
                    Math.clamp(defaultMaxTicks, 20, 72_000),
                    Math.clamp(maxTraceSteps, 10, 200),
                    Math.clamp(maxChatMessagesPerRun, 0, 50)
            );
        }
    }

    public record SkillSaveInput(
            String skillId,
            String modId,
            String modVersion,
            String title,
            String description,
            String source,
            List<String> tags,
            JsonObject paramsSchema
    ) {
    }

    public record SkillRunInput(
            String skillId,
            String source,
            JsonObject params,
            Integer maxTicks,
            boolean dryValidateOnly
    ) {
    }
}
