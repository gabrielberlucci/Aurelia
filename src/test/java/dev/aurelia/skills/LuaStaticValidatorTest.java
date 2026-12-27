package dev.aurelia.skills;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LuaStaticValidatorTest {

    @Test
    void acceptsCleanSkillWithHostApiV1AndIgnoresCommentsAndStrings() {
        String lua = """
                -- Mentioning os.execute, io.open, require, debug, loadstring in comments is safe!
                --[[
                    Multi-line comment with dofile("x") and string.dump(f)
                ]]
                function run(params)
                    local note = "require('os') and io.open and host.nonexistent are just string literals"
                    host.log("info", note)
                    local count = host.inventory_count("minecraft:iron_ore")
                    return { ok = true, summary = "ok", count = count, errors = host.empty_array() }
                end
                """;
        SkillRecord.ValidationResult res = LuaStaticValidator.validate(lua, "valid_skill_1");
        assertTrue(res.ok(), () -> "Unexpected errors: " + res.errors());
        assertTrue(res.errors().isEmpty());
        assertTrue(res.warnings().isEmpty());
    }

    @Test
    void rejectsSyntaxErrorsWithExactLineNumber() {
        String lua = """
                function run(params)
                    local a = 1
                    local b = (2 +
                    return { ok = true }
                end
                """;
        SkillRecord.ValidationResult res = LuaStaticValidator.validate(lua);
        assertFalse(res.ok());
        assertTrue(res.errors().stream().anyMatch(e -> "syntax_error".equals(e.code()) && e.line() >= 3));
    }

    @Test
    void rejectsForbiddenGlobalsAndStringDumpAndGlobalTableEscape() {
        String lua = """
                function run(params)
                    os.execute("whoami")
                    io.open("/etc/passwd")
                    require("socket")
                    local d = string.dump(run)
                    local g = _G["loadstring"]
                    debug.sethook()
                    collectgarbage("collect")
                    return { ok = true }
                end
                """;
        SkillRecord.ValidationResult res = LuaStaticValidator.validate(lua);
        assertFalse(res.ok());
        assertTrue(res.errors().stream().anyMatch(e -> "forbidden_api".equals(e.code()) && e.line() == 2));
        assertTrue(res.errors().stream().anyMatch(e -> "forbidden_api".equals(e.code()) && e.line() == 3));
        assertTrue(res.errors().stream().anyMatch(e -> "forbidden_api".equals(e.code()) && e.line() == 4));
        assertTrue(res.errors().stream().anyMatch(e -> "forbidden_api".equals(e.code()) && e.line() == 5));
        assertTrue(res.errors().stream().anyMatch(e -> "forbidden_api".equals(e.code()) && e.line() == 6));
        assertTrue(res.errors().stream().anyMatch(e -> "forbidden_api".equals(e.code()) && e.line() == 7));
        assertTrue(res.errors().stream().anyMatch(e -> "forbidden_api".equals(e.code()) && e.line() == 8));
    }

    @Test
    void rejectsMissingEntryPointAndUnknownHostMethods() {
        String lua = """
                local function run(params)
                    host.teleport_anywhere(0, 100, 0)
                    return { ok = true }
                end
                """;
        SkillRecord.ValidationResult res = LuaStaticValidator.validate(lua);
        assertFalse(res.ok());
        assertTrue(res.errors().stream().anyMatch(e -> "missing_entry_point".equals(e.code())));
        assertTrue(res.errors().stream().anyMatch(e -> "unknown_host_method".equals(e.code()) && e.line() == 2));
    }

    @Test
    void emitsNonBlockingWarningsForDynamicHostLookupLegacySlotIndexAndUnboundedWhileTrue() {
        String lua = """
                function run(params)
                    local fn = "log"
                    host[fn]("info", "dynamic")
                    host.container_transfer("inventory", { x = 0, y = 64, z = 0 }, { slot_index = 0 }, 1)
                    while true do
                        local x = 1 + 1
                    end
                    return { ok = true }
                end
                """;
        SkillRecord.ValidationResult res = LuaStaticValidator.validate(lua);
        assertTrue(res.ok(), "Warnings should not block validation");
        assertEquals(3, res.warnings().size());
        assertTrue(res.warnings().stream().anyMatch(w -> "dynamic_host_lookup".equals(w.code())));
        assertTrue(res.warnings().stream().anyMatch(w -> "deprecated_slot_index".equals(w.code())));
        assertTrue(res.warnings().stream().anyMatch(w -> "unbounded_while_true".equals(w.code())));
    }
}
