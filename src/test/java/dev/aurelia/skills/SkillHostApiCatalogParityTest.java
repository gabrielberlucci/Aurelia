package dev.aurelia.skills;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.aurelia.action.CompanionAction;
import dev.aurelia.bridge.EventQueue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillHostApiCatalogParityTest {

    @TempDir
    Path tempDir;

    @Test
    void catalogMatchesEveryRegisteredLuaHostBindingOneToOne() throws Exception {
        var session = LuaSandboxEngine.createSession(
                "catalog-parity", "inline", "function run() return { ok = true } end", new JsonObject(),
                new MinimalBridge(), SkillRecord.SkillRunConfig.defaults(), 50
        );
        Set<String> registered = new LinkedHashSet<>(session.registeredHostMethodNames());
        Set<String> catalog = SkillHostApiCatalog.methodNames();
        assertEquals(catalog, registered,
                "LuaSandboxEngine host.* registrations must match SkillHostApiCatalog exactly");
        assertEquals(28, catalog.size());
        assertTrue(catalog.contains("host.spatial_summary"));
        assertTrue(registered.contains("host.spatial_summary"));
        assertEquals(catalog.size(), new LinkedHashSet<>(LuaStaticValidator.ALLOWED_HOST_METHODS).size() + 0);
        assertEquals(SkillHostApiCatalog.shortMethodNames(), LuaStaticValidator.ALLOWED_HOST_METHODS);
    }

    @Test
    void everyCatalogEntryHasCompleteMetadataAndUniqueNames() {
        Set<String> seen = new LinkedHashSet<>();
        for (SkillHostApiCatalog.MethodSpec spec : SkillHostApiCatalog.methods()) {
            assertTrue(seen.add(spec.name()), "Duplicate catalog entry: " + spec.name());
            assertTrue(spec.name().startsWith("host."));
            assertTrue(SkillHostApiCatalog.isValidCategory(spec.category()), spec.name());
            assertNotNull(spec.signature());
            assertFalse(spec.signature().isBlank(), spec.name());
            assertNotNull(spec.summary());
            assertFalse(spec.summary().isBlank(), spec.name());
            assertFalse(spec.params().isEmpty(), spec.name() + " must document params");
            assertFalse(spec.returns().isEmpty(), spec.name() + " must document returns");
            assertFalse(spec.errors().isEmpty(), spec.name() + " must document errors");
            assertFalse(spec.example().isBlank(), spec.name() + " must include a Lua example");
            for (SkillHostApiCatalog.Param p : spec.params()) {
                assertFalse(p.name().isBlank());
                assertFalse(p.type().isBlank());
                assertFalse(p.constraints().isBlank());
            }
            for (SkillHostApiCatalog.ReturnField r : spec.returns()) {
                assertFalse(r.name().isBlank());
                assertFalse(r.type().isBlank());
            }
        }
        assertEquals(28, seen.size());
    }

    @Test
    void hostApiResponseFiltersByCategoryAndMethod() {
        Map<String, Object> all = SkillHostApiCatalog.response(null, null);
        assertEquals(SkillHostApiCatalog.API_VERSION, all.get("api_version"));
        assertEquals(28, all.get("method_count"));
        assertEquals(28, ((List<?>) all.get("methods")).size());

        Map<String, Object> world = SkillHostApiCatalog.response("world", null);
        assertTrue((Integer) world.get("method_count") >= 3);
        List<?> worldMethods = (List<?>) world.get("methods");
        assertTrue(worldMethods.stream().allMatch(m -> "world".equals(((Map<?, ?>) m).get("category"))));
        assertTrue(worldMethods.stream().anyMatch(m -> "host.spatial_summary".equals(((Map<?, ?>) m).get("name"))));

        Map<String, Object> byMethod = SkillHostApiCatalog.response(null, "spatial_summary");
        assertEquals(1, byMethod.get("method_count"));
        @SuppressWarnings("unchecked")
        Map<String, Object> only = (Map<String, Object>) ((List<?>) byMethod.get("methods")).get(0);
        assertEquals("host.spatial_summary", only.get("name"));
        assertFalse((Boolean) only.get("yielding"));

        Map<String, Object> byFullMethod = SkillHostApiCatalog.response(null, "host.place_block");
        assertEquals(1, byFullMethod.get("method_count"));
        Map<String, Object> missing = SkillHostApiCatalog.response(null, "definitely_missing");
        assertEquals(0, missing.get("method_count"));
    }

    @Test
    void luaSpatialSummaryBindingUsesBridgeAndRecordsTrace() throws Exception {
        RecordingBridge bridge = new RecordingBridge();
        String lua = """
                function run(params)
                    local s = host.spatial_summary({ radius = 99, include_multiblocks = false, center = { x = 1.5, y = 64, z = 2.5 } })
                    return { ok = s.ok, enclosed = s.enclosed, radius = s.radius }
                end
                """;
        var session = LuaSandboxEngine.createSession(
                "spatial-lua", "inline", lua, new JsonObject(),
                bridge, SkillRecord.SkillRunConfig.defaults(), 50
        );
        LuaSandboxEngine.TickStepResult result = null;
        for (int i = 0; i < 20 && !session.isFinished(); i++) {
            result = session.stepTick();
        }
        assertNotNull(result);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, result.status());
        assertEquals(Boolean.TRUE, result.returnValue().get("ok"));
        assertEquals(Boolean.TRUE, result.returnValue().get("enclosed"));
        assertEquals(99, bridge.lastSpatialRadius.get());
        assertEquals(false, bridge.lastIncludeMultiblocks.get());
        assertNotNull(bridge.lastSpatialCenter);
        assertEquals(1.5, bridge.lastSpatialCenter.x(), 1e-6);
        var trace = session.stepTrace().toResponseList();
        assertEquals(1, trace.size());
        assertEquals("host.spatial_summary", trace.get(0).get("call"));
        assertTrue(session.hostFailures().isEmpty());
    }

    @Test
    void ignoredFailedPlaceBlockStillSurfacesBoundedHostFailuresInCompletionAndStepTrace() throws Exception {
        RecordingBridge bridge = new RecordingBridge();
        bridge.placeFailure = true;
        String lua = """
                function run(params)
                    -- Deliberately ignore res.ok, mimicking a script that simply places and returns.
                    host.place_block({ item_id = "minecraft:torch", x = 20, y = 80, z = 5 })
                    return { ok = true, summary = "attempted placement" }
                end
                """;
        var session = LuaSandboxEngine.createSession(
                "host-failure", "inline", lua, new JsonObject(),
                bridge, SkillRecord.SkillRunConfig.defaults(), 60
        );
        SkillStore store = new SkillStore(tempDir);
        EventQueue eventQueue = new EventQueue();
        SkillRunAction action = new SkillRunAction("act-skill-test", session, eventQueue, store, null);

        CompanionAction.ActionTickResult actionResult = null;
        for (int i = 0; i < 20; i++) {
            actionResult = action.tick(null);
            if (actionResult.state() != CompanionAction.ActionTickResult.State.RUNNING) {
                break;
            }
        }
        assertNotNull(actionResult);
        assertEquals(CompanionAction.ActionTickResult.State.COMPLETED, actionResult.state());
        assertEquals(Boolean.TRUE, actionResult.details().get("result") instanceof Map<?, ?> r
                ? r.get("ok") : null);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> hostFailures =
                (List<Map<String, Object>>) actionResult.details().get("host_failures");
        assertNotNull(hostFailures);
        assertEquals(1, hostFailures.size());
        Map<String, Object> failure = hostFailures.get(0);
        assertEquals("host.place_block", failure.get("call"));
        assertEquals("out_of_reach", failure.get("error"));
        assertEquals("Target remains outside survival reach", failure.get("reason"));
        assertTrue(((Number) failure.get("lua_line")).intValue() >= 2);
        assertNotNull(failure.get("args"));
        @SuppressWarnings("unchecked")
        Map<String, Object> failureDetails = (Map<String, Object>) failure.get("details");
        assertNotNull(failureDetails);
        assertEquals(7.2, ((Number) failureDetails.get("distance")).doubleValue(), 1e-6);
        assertEquals(4.5, ((Number) failureDetails.get("max_reach")).doubleValue(), 1e-6);
        assertNotNull(failureDetails.get("target_pos"));
        assertNotNull(failureDetails.get("blockage"));

        List<?> stepTrace = (List<?>) actionResult.details().get("step_trace");
        assertNotNull(stepTrace);
        assertEquals(1, stepTrace.size());
        @SuppressWarnings("unchecked")
        Map<String, Object> step = (Map<String, Object>) stepTrace.get(0);
        assertEquals(false, step.get("ok"));
        assertEquals("host.place_block", step.get("call"));
        assertEquals("out_of_reach", step.get("error_code"));
        assertEquals("Target remains outside survival reach", step.get("reason"));
        assertEquals(1, session.hostFailures().size());
    }

    @Test
    void reachablePlaceBlockApproachYieldsSuccessWithoutHostFailures() throws Exception {
        RecordingBridge bridge = new RecordingBridge();
        bridge.placeApproachTicks = 2;
        String lua = """
                function run(params)
                    local res = host.place_block({ item_id = "minecraft:torch", x = 4, y = 65, z = 1 })
                    return { ok = res.ok, block_id = res.block_id }
                end
                """;
        var session = LuaSandboxEngine.createSession(
                "reachable-place", "inline", lua, new JsonObject(),
                bridge, SkillRecord.SkillRunConfig.defaults(), 60
        );
        LuaSandboxEngine.TickStepResult result = null;
        int yieldedTicks = 0;
        for (int i = 0; i < 20 && !session.isFinished(); i++) {
            result = session.stepTick();
            if (result.status() == LuaSandboxEngine.SessionStatus.YIELDED_WAITING_ACTION) {
                yieldedTicks++;
            }
        }
        assertNotNull(result);
        assertEquals(LuaSandboxEngine.SessionStatus.COMPLETED, result.status());
        assertEquals(Boolean.TRUE, result.returnValue().get("ok"));
        assertEquals("minecraft:torch", result.returnValue().get("block_id"));
        assertTrue(yieldedTicks >= 1, "Placement should yield while approaching");
        assertTrue(session.hostFailures().isEmpty());
    }

    private static final class RecordingBridge implements SkillHostBridge {
        boolean placeFailure = false;
        int placeApproachTicks = 0;
        final AtomicInteger lastSpatialRadius = new AtomicInteger(-1);
        final java.util.concurrent.atomic.AtomicBoolean lastIncludeMultiblocks =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        volatile Vec3d lastSpatialCenter;

        @Override
        public void log(String level, String message) {
        }

        @Override
        public boolean chat(String message) {
            return true;
        }

        @Override
        public int inventoryCount(String itemId) {
            return 0;
        }

        @Override
        public List<Map<String, Object>> storageSearch(String query) {
            return List.of();
        }

        @Override
        public List<Map<String, Object>> findBlocks(String blockId, int radius) {
            return List.of();
        }

        @Override
        public Map<String, Object> containerInspect(int x, int y, int z, List<String> probeItems) {
            return Map.of("ok", false, "error", "not_container");
        }

        @Override
        public Map<String, Object> adapterCall(String adapterId, String action, Map<String, Object> params) {
            return Map.of("ok", false, "error", "unsupported");
        }

        @Override
        public JsonElement stateGet(String skillId, String key) {
            return null;
        }

        @Override
        public void stateSet(String skillId, String key, JsonElement value) {
        }

        @Override
        public PendingHostOperation startMoveTo(double x, double y, double z) {
            return immediate(Map.of("ok", true));
        }

        @Override
        public PendingHostOperation startContainerTransfer(TransferSpec spec) {
            return immediate(Map.of("ok", true, "moved", 1));
        }

        @Override
        public PendingHostOperation startCraft(String itemId, int count) {
            return immediate(Map.of("ok", true, "crafted", count));
        }

        @Override
        public Map<String, Object> collectEnvironmentDiagnostics(Map<String, Object> lastInspectedContainer) {
            return Map.of();
        }

        @Override
        public Map<String, Object> spatialSummary(Vec3d center, int radius, boolean includeMultiblocks) {
            lastSpatialCenter = center;
            lastSpatialRadius.set(radius);
            lastIncludeMultiblocks.set(includeMultiblocks);
            return Map.of(
                    "ok", true,
                    "enclosed", true,
                    "radius", Math.clamp(radius, 3, 16),
                    "exits", List.of(),
                    "directions", Map.of(),
                    "clearance", Map.of(),
                    "obstacles_summary", Map.of(),
                    "multiblocks", List.of()
            );
        }

        @Override
        public PendingHostOperation startPlaceBlock(PlaceSpec spec) {
            if (placeFailure) {
                return immediate(Map.of(
                        "ok", false,
                        "error", "out_of_reach",
                        "reason", "Target remains outside survival reach",
                        "distance", 7.2,
                        "max_reach", 4.5,
                        "target_pos", Map.of("x", 20, "y", 80, "z", 5),
                        "blockage", Map.of("reason", "blocked by wall", "dominant_blocks", List.of("minecraft:stone"))
                ));
            }
            int ticks = Math.max(0, placeApproachTicks);
            return new PendingHostOperation() {
                int remaining = ticks;

                @Override
                public Map<String, Object> tryCompleteImmediately() {
                    if (remaining <= 0) {
                        return Map.of("ok", true, "block_id", spec.itemId(), "placed_count", 1);
                    }
                    return null;
                }

                @Override
                public OperationTickResult tick() {
                    remaining--;
                    if (remaining <= 0) {
                        return OperationTickResult.completed(Map.of(
                                "ok", true, "block_id", spec.itemId(), "placed_count", 1));
                    }
                    return OperationTickResult.running();
                }
            };
        }

        private static PendingHostOperation immediate(Map<String, Object> result) {
            return new PendingHostOperation() {
                @Override
                public Map<String, Object> tryCompleteImmediately() {
                    return result;
                }

                @Override
                public OperationTickResult tick() {
                    return OperationTickResult.completed(result);
                }
            };
        }
    }

    private static final class MinimalBridge implements SkillHostBridge {
        @Override
        public void log(String level, String message) {
        }

        @Override
        public boolean chat(String message) {
            return false;
        }

        @Override
        public int inventoryCount(String itemId) {
            return 0;
        }

        @Override
        public List<Map<String, Object>> storageSearch(String query) {
            return List.of();
        }

        @Override
        public List<Map<String, Object>> findBlocks(String blockId, int radius) {
            return List.of();
        }

        @Override
        public Map<String, Object> containerInspect(int x, int y, int z, List<String> probeItems) {
            return Map.of("ok", false);
        }

        @Override
        public Map<String, Object> adapterCall(String adapterId, String action, Map<String, Object> params) {
            return Map.of("ok", false);
        }

        @Override
        public JsonElement stateGet(String skillId, String key) {
            return null;
        }

        @Override
        public void stateSet(String skillId, String key, JsonElement value) {
        }

        @Override
        public PendingHostOperation startMoveTo(double x, double y, double z) {
            return () -> OperationTickResult.completed(Map.of("ok", false));
        }

        @Override
        public PendingHostOperation startContainerTransfer(TransferSpec spec) {
            return () -> OperationTickResult.completed(Map.of("ok", false, "moved", 0));
        }

        @Override
        public PendingHostOperation startCraft(String itemId, int count) {
            return () -> OperationTickResult.completed(Map.of("ok", false, "crafted", 0));
        }

        @Override
        public Map<String, Object> collectEnvironmentDiagnostics(Map<String, Object> lastInspectedContainer) {
            return Map.of();
        }
    }
}
