package dev.aurelia.bridge;

import dev.aurelia.storage.BlockInspectionSupport;
import dev.aurelia.storage.ContainerTransferContract;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ErrorHintPolicyTest {

    @Test
    void containerGapHintPointsToInspectBlockApiBeforeAdapter() {
        String hint = ErrorHintPolicy.hintFor("not_a_container");
        assertTrue(hint.contains("host.inspect_block_api"));
        assertTrue(hint.contains("/world/inspect_block_api"));
        assertTrue(hint.contains("dedicated mod adapter"));
        assertTrue(hint.indexOf("host.inspect_block_api") < hint.indexOf("adapter"));
    }

    @Test
    void genericAndModApiHintsKeepAdapterAsLastResort() {
        String generic = ErrorHintPolicy.hintFor("something_unknown");
        assertTrue(generic.contains("/skills/host_api"));
        assertTrue(generic.contains("/skills/run"));
        assertTrue(generic.contains("dedicated mod adapter is only needed"));

        String modApi = ErrorHintPolicy.hintFor("mod_api_disabled");
        assertTrue(modApi.contains("/world/inspect_block"));
        assertTrue(modApi.contains("host.*"));
        assertTrue(modApi.contains("only needed"));
    }

    @Test
    void withHintAttachesToBothErrorPayloadFormatsWithoutTouchingSuccessOrExistingHint() {
        Map<String, Object> okPayload = Map.of("ok", true, "block_id", "minecraft:stone");
        assertSame(okPayload, ErrorHintPolicy.withHint(okPayload));

        Map<String, Object> okFalse = new LinkedHashMap<>();
        okFalse.put("ok", false);
        okFalse.put("code", "not_a_container");
        okFalse.put("message", "Block exposes neither MenuProvider nor IItemHandler");
        Map<String, Object> hinted = ErrorHintPolicy.withHint(okFalse);
        assertTrue(String.valueOf(hinted.get("hint")).contains("host.inspect_block_api"));
        assertFalse(okFalse.containsKey("hint"), "withHint must not mutate the source map");

        Map<String, Object> httpError = Map.of("error", "Endpoint not found", "code", "not_found");
        assertTrue(String.valueOf(ErrorHintPolicy.withHint(httpError).get("hint")).contains("/openapi.yaml"));

        Map<String, Object> alreadyHinted = new LinkedHashMap<>();
        alreadyHinted.put("ok", false);
        alreadyHinted.put("code", "out_of_reach");
        alreadyHinted.put("hint", "custom hint");
        assertEquals("custom hint", ErrorHintPolicy.withHint(alreadyHinted).get("hint"));
    }

    @Test
    void failureEventsGetHintsEvenWithoutOkFlag() {
        Map<String, Object> buildFailed = new LinkedHashMap<>();
        buildFailed.put("code", "out_of_reach");
        buildFailed.put("reason", "Build position is outside reach");
        Map<String, Object> hinted = ErrorHintPolicy.withHintForEvent("build_failed", buildFailed);
        assertTrue(String.valueOf(hinted.get("hint")).contains("Move the companion"));

        Map<String, Object> successEvent = Map.of("build_id", "bld-1", "placed", 12);
        assertSame(successEvent, ErrorHintPolicy.withHintForEvent("build_completed", successEvent));
        assertNull(successEvent.get("hint"));
    }

    @Test
    void sharedErrorBuildersIncludeHints() {
        Map<String, Object> inspectError = BlockInspectionSupport.errorResponse(
                "not_a_container", "no menu"
        );
        assertTrue(String.valueOf(inspectError.get("hint")).contains("host.inspect_block_api"));

        Map<String, Object> transferError = ContainerTransferContract.errorResponse(
                "inventory_full", "Inventory is full", 16
        );
        assertTrue(String.valueOf(transferError.get("hint")).contains("free slots"));
        assertEquals("inventory_full", transferError.get("code"));
    }
}
