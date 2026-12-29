package dev.aurelia.skills;

import dev.aurelia.action.CompanionAction;
import dev.aurelia.bridge.EventQueue;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * {@link CompanionAction} wrapper executing a Cobalt {@link LuaSandboxEngine.SkillExecutionSession}
 * inside {@code ActionRunner} at 20 TPS, preserving survival/combat preemption, social chat pause,
 * and {@code POST /action/stop} cancellation while emitting {@code skill_started},
 * {@code skill_completed}, {@code skill_failed}, and {@code skill_cancelled} events.
 */
public final class SkillRunAction implements CompanionAction {

    private final String actionId;
    private final LuaSandboxEngine.SkillExecutionSession session;
    private final EventQueue eventQueue;
    private final SkillStore skillStore;
    private final Consumer<SkillRecord.LastRunSummary> onFinishedCallback;

    private boolean startedEventPublished = false;

    public SkillRunAction(
            String actionId,
            LuaSandboxEngine.SkillExecutionSession session,
            EventQueue eventQueue,
            SkillStore skillStore,
            Consumer<SkillRecord.LastRunSummary> onFinishedCallback
    ) {
        this.actionId = Objects.requireNonNull(actionId, "actionId");
        this.session = Objects.requireNonNull(session, "session");
        this.eventQueue = Objects.requireNonNull(eventQueue, "eventQueue");
        this.skillStore = Objects.requireNonNull(skillStore, "skillStore");
        this.onFinishedCallback = onFinishedCallback;
    }

    @Override
    public String id() {
        return actionId;
    }

    @Override
    public String type() {
        return "skill_run";
    }

    @Override
    public String statusLabel() {
        String label = "skill:" + session.skillId();
        return label.length() <= 32 ? label : label.substring(0, 32);
    }

    public LuaSandboxEngine.SkillExecutionSession session() {
        return session;
    }

    public void publishStartedEvent() {
        if (startedEventPublished) {
            return;
        }
        startedEventPublished = true;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("run_id", session.runId());
        payload.put("action_id", actionId);
        payload.put("skill_id", session.skillId());
        eventQueue.publish("skill_started", payload);
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        publishStartedEvent();
        LuaSandboxEngine.TickStepResult step = session.stepTick();
        return switch (step.status()) {
            case RUNNING, YIELDED_TICK_SLICE, YIELDED_WAITING_ACTION -> ActionTickResult.running();
            case COMPLETED -> {
                Map<String, Object> resultMap = step.returnValue() != null ? step.returnValue() : Map.of("ok", true);
                String summaryText = resultMap.get("summary") != null
                        ? String.valueOf(resultMap.get("summary"))
                        : (Boolean.FALSE.equals(resultMap.get("ok")) ? "completed with ok=false" : "completed");

                SkillRecord.LastRunSummary lastRun = new SkillRecord.LastRunSummary(
                        session.runId(),
                        "completed",
                        Instant.now().toString(),
                        summaryText,
                        step.elapsedTicks(),
                        step.totalInstructions(),
                        null
                );
                recordFinish(lastRun);

                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("run_id", session.runId());
                payload.put("action_id", actionId);
                payload.put("skill_id", session.skillId());
                payload.put("ticks", step.elapsedTicks());
                payload.put("instructions", step.totalInstructions());
                payload.put("steps", session.stepCount());
                payload.put("result", resultMap);
                payload.put("host_failures", session.hostFailures());
                payload.put("step_trace", session.stepTrace().toResponseList());
                eventQueue.publish("skill_completed", payload);
                yield ActionTickResult.completed(payload);
            }
            case FAILED -> {
                SkillRecord.FailureDiagnostics diag = step.failureDiagnostics();
                String code = diag != null ? diag.errorCode() : "skill_failed";
                String message = diag != null ? diag.errorMessage() : "Skill execution failed";

                SkillRecord.LastRunSummary lastRun = new SkillRecord.LastRunSummary(
                        session.runId(),
                        "failed",
                        Instant.now().toString(),
                        code + ": " + message,
                        step.elapsedTicks(),
                        step.totalInstructions(),
                        diag
                );
                recordFinish(lastRun);

                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("run_id", session.runId());
                payload.put("action_id", actionId);
                payload.put("skill_id", session.skillId());
                payload.put("ticks", step.elapsedTicks());
                payload.put("instructions", step.totalInstructions());
                payload.put("steps", session.stepCount());
                if (diag != null) {
                    payload.putAll(diag.toResponseMap());
                } else {
                    payload.put("error_code", code);
                    payload.put("error_message", message);
                }
                payload.put("host_failures", session.hostFailures());
                eventQueue.publish("skill_failed", payload);
                yield ActionTickResult.failed(code, message, payload);
            }
            case CANCELLED -> ActionTickResult.failed("cancelled", "Skill cancelled", summary());
        };
    }

    @Override
    public void onCancel(ActionContext ctx) {
        session.cancel();
        ctx.locomotion().stop(ctx.companion());

        SkillRecord.LastRunSummary lastRun = new SkillRecord.LastRunSummary(
                session.runId(),
                "cancelled",
                Instant.now().toString(),
                "Cancelled by stop request or replacement action",
                session.elapsedTicks(),
                session.totalInstructions(),
                null
        );
        recordFinish(lastRun);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("run_id", session.runId());
        payload.put("action_id", actionId);
        payload.put("skill_id", session.skillId());
        payload.put("ticks", session.elapsedTicks());
        payload.put("instructions", session.totalInstructions());
        payload.put("steps", session.stepCount());
        payload.put("step_trace", session.stepTrace().toResponseList());
        payload.put("host_failures", session.hostFailures());
        eventQueue.publish("skill_cancelled", payload);
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("run_id", session.runId());
        map.put("skill_id", session.skillId());
        map.put("status", session.status().name().toLowerCase(java.util.Locale.ROOT));
        map.put("ticks", session.elapsedTicks());
        map.put("instructions", session.totalInstructions());
        map.put("steps", session.stepCount());
        return map;
    }

    private void recordFinish(SkillRecord.LastRunSummary lastRun) {
        if (!"inline".equals(session.skillId())) {
            skillStore.recordLastRun(session.skillId(), lastRun);
        }
        if (onFinishedCallback != null) {
            onFinishedCallback.accept(lastRun);
        }
    }
}
