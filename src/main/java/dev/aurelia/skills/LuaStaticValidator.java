package dev.aurelia.skills;

import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaState;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.compiler.CompileException;
import org.squiddev.cobalt.compiler.LoadState;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java static pre-validator for Aurelia Lua 5.2 skills.
 * Compiles source via Cobalt without executing bytecode, blocks forbidden sandbox globals/APIs,
 * checks the canonical {@code function run(params)} entry point, validates static {@code host.*}
 * methods against the Host API v2 allow-list, and emits non-blocking warnings for risky patterns.
 */
public final class LuaStaticValidator {

    public static final Set<String> FORBIDDEN_GLOBALS = Set.of(
            "os",
            "io",
            "package",
            "require",
            "dofile",
            "loadfile",
            "load",
            "loadstring",
            "debug",
            "collectgarbage",
            "luajava",
            "setfenv",
            "getfenv"
    );

    public static final Set<String> ALLOWED_HOST_METHODS = Set.of(
            "log",
            "chat",
            "inventory_count",
            "storage_search",
            "find_blocks",
            "move_to",
            "container_inspect",
            "container_transfer",
            "craft",
            "adapter_call",
            "sleep_ticks",
            "state_get",
            "state_set",
            "empty_array",
            "abort",
            // Host API v2
            "inspect_block",
            "click_menu_button",
            "select_slot",
            "drop_item",
            "knowledge_recipe",
            "place_block",
            "mine_block",
            "interact_block",
            "use_item",
            "build_blueprint",
            // Dynamic Mod API Bridge (m26)
            "inspect_block_api",
            "invoke_block_api"
    );

    private static final Pattern COMPILE_LINE_PATTERN = Pattern.compile(":(\\d+):");

    private LuaStaticValidator() {
    }

    /**
     * Validates a Lua skill source string without executing it.
     */
    public static SkillRecord.ValidationResult validate(String source) {
        return validate(source, null);
    }

    /**
     * Validates a Lua skill source string and optional {@code skill_id} without executing it.
     */
    public static SkillRecord.ValidationResult validate(String source, String optionalSkillId) {
        List<SkillRecord.ValidationIssue> errors = new ArrayList<>();
        List<SkillRecord.ValidationIssue> warnings = new ArrayList<>();

        if (optionalSkillId != null) {
            String trimmedId = optionalSkillId.trim().toLowerCase(java.util.Locale.ROOT);
            if (!SkillStore.SKILL_ID_PATTERN.matcher(trimmedId).matches()) {
                errors.add(new SkillRecord.ValidationIssue(
                        "invalid_skill_id",
                        "skill_id must match ^[a-z0-9_-]{1,64}$",
                        1,
                        "error"
                ));
            }
        }

        if (source == null || source.isBlank()) {
            errors.add(new SkillRecord.ValidationIssue(
                    "empty_source",
                    "Lua skill source must not be empty",
                    1,
                    "error"
            ));
            return new SkillRecord.ValidationResult(false, List.copyOf(errors), List.copyOf(warnings), 0, 0);
        }

        byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
        int lineCount = countLines(source);
        if (bytes.length > SkillStore.MAX_SOURCE_BYTES) {
            errors.add(new SkillRecord.ValidationIssue(
                    "source_too_large",
                    "Lua source is " + bytes.length + " bytes (max " + SkillStore.MAX_SOURCE_BYTES + " bytes)",
                    1,
                    "error"
            ));
            return new SkillRecord.ValidationResult(false, List.copyOf(errors), List.copyOf(warnings), bytes.length, lineCount);
        }

        // 1. Compile with Cobalt chunk loader without executing any bytecode.
        boolean compiledOk = compileSyntaxCheck(bytes, errors);

        // 2. Comment/string-aware Lua lexical scan for forbidden APIs, entry point, host.* allow-list, and warnings.
        List<Token> tokens = tokenize(source);
        inspectTokens(tokens, errors, warnings);

        boolean ok = compiledOk && errors.isEmpty();
        return new SkillRecord.ValidationResult(ok, List.copyOf(errors), List.copyOf(warnings), bytes.length, lineCount);
    }

    private static boolean compileSyntaxCheck(byte[] bytes, List<SkillRecord.ValidationIssue> errors) {
        try {
            LuaState state = new LuaState();
            LoadState.load(state, new ByteArrayInputStream(bytes), "=skill", new LuaTable());
            return true;
        } catch (CompileException | LuaError e) {
            String msg = e.getMessage() != null ? e.getMessage() : "Lua syntax error";
            int line = extractLineNumber(msg);
            errors.add(new SkillRecord.ValidationIssue("syntax_error", msg, line, "error"));
            return false;
        }
    }

    private static void inspectTokens(
            List<Token> tokens,
            List<SkillRecord.ValidationIssue> errors,
            List<SkillRecord.ValidationIssue> warnings
    ) {
        boolean hasEntryPoint = false;
        int blockDepth = 0;

        for (int i = 0; i < tokens.size(); i++) {
            Token tok = tokens.get(i);
            Token prev = i > 0 ? tokens.get(i - 1) : null;
            Token next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
            Token next2 = i + 2 < tokens.size() ? tokens.get(i + 2) : null;
            Token next3 = i + 3 < tokens.size() ? tokens.get(i + 3) : null;

            // Track global entry point: top-level `function run(` or `run = function(`
            if (tok.kind == TokenKind.IDENT) {
                if ("function".equals(tok.text)
                        && blockDepth == 0
                        && (prev == null || !"local".equals(prev.text))
                        && next != null && next.kind == TokenKind.IDENT && "run".equals(next.text)
                        && next2 != null && "(".equals(next2.text)) {
                    hasEntryPoint = true;
                } else if ("run".equals(tok.text)
                        && blockDepth == 0
                        && (prev == null || (!"local".equals(prev.text) && !".".equals(prev.text) && !":".equals(prev.text)))
                        && next != null && "=".equals(next.text)
                        && next2 != null && next2.kind == TokenKind.IDENT && "function".equals(next2.text)
                        && next3 != null && "(".equals(next3.text)) {
                    hasEntryPoint = true;
                }
            }

            // Track block nesting depth for entry point & while-true analysis
            if (tok.kind == TokenKind.IDENT) {
                if ("function".equals(tok.text) || "do".equals(tok.text) || "then".equals(tok.text) || "repeat".equals(tok.text)) {
                    blockDepth++;
                } else if ("end".equals(tok.text) || "until".equals(tok.text)) {
                    blockDepth = Math.max(0, blockDepth - 1);
                }
            }

            // 1. Forbidden global identifiers (not property access after `.` or `:`, and not table key `foo =` inside `{...}`)
            if (tok.kind == TokenKind.IDENT && FORBIDDEN_GLOBALS.contains(tok.text)) {
                boolean isMemberAccess = prev != null && (".".equals(prev.text) || ":".equals(prev.text));
                boolean isGlobalTableAccess = prev != null && ".".equals(prev.text)
                        && i >= 2 && tokens.get(i - 2).kind == TokenKind.IDENT && "_G".equals(tokens.get(i - 2).text);
                if (!isMemberAccess || isGlobalTableAccess) {
                    errors.add(new SkillRecord.ValidationIssue(
                            "forbidden_api",
                            "Forbidden sandbox global '" + tok.text + "' is not allowed",
                            tok.line,
                            "error"
                    ));
                }
            }

            // 2. Block `_G["os"]` / `_G['require']` dynamic access to forbidden globals
            if (tok.kind == TokenKind.IDENT && "_G".equals(tok.text)
                    && next != null && "[".equals(next.text)
                    && next2 != null && next2.kind == TokenKind.STRING
                    && FORBIDDEN_GLOBALS.contains(next2.text)) {
                errors.add(new SkillRecord.ValidationIssue(
                        "forbidden_api",
                        "Forbidden sandbox global access via _G[\"" + next2.text + "\"] is not allowed",
                        tok.line,
                        "error"
                ));
            }

            // 3. Block `string.dump` and `string["dump"]`
            if (tok.kind == TokenKind.IDENT && "string".equals(tok.text)
                    && (prev == null || (!".".equals(prev.text) && !":".equals(prev.text)))) {
                if (next != null && (".".equals(next.text) || ":".equals(next.text))
                        && next2 != null && next2.kind == TokenKind.IDENT && "dump".equals(next2.text)) {
                    errors.add(new SkillRecord.ValidationIssue(
                            "forbidden_api",
                            "Forbidden API 'string.dump' is not allowed",
                            tok.line,
                            "error"
                    ));
                } else if (next != null && "[".equals(next.text)
                        && next2 != null && next2.kind == TokenKind.STRING && "dump".equals(next2.text)) {
                    errors.add(new SkillRecord.ValidationIssue(
                            "forbidden_api",
                            "Forbidden API 'string[\"dump\"]' is not allowed",
                            tok.line,
                            "error"
                    ));
                }
            }

            // 4. Validate static `host.<name>` against allow-list and warn on dynamic `host[...]`
            if (tok.kind == TokenKind.IDENT && "host".equals(tok.text)
                    && (prev == null || (!".".equals(prev.text) && !":".equals(prev.text)))) {
                if (next != null && (".".equals(next.text) || ":".equals(next.text))
                        && next2 != null && next2.kind == TokenKind.IDENT) {
                    if (!ALLOWED_HOST_METHODS.contains(next2.text)) {
                        errors.add(new SkillRecord.ValidationIssue(
                                "unknown_host_method",
                                "Unknown host API method 'host." + next2.text + "' (not in Host API v2)",
                                next2.line,
                                "error"
                        ));
                    }
                } else if (next != null && "[".equals(next.text)) {
                    if (next2 != null && next2.kind == TokenKind.STRING) {
                        if (!ALLOWED_HOST_METHODS.contains(next2.text)) {
                            errors.add(new SkillRecord.ValidationIssue(
                                    "unknown_host_method",
                                    "Unknown host API method 'host[\"" + next2.text + "\"]' (not in Host API v2)",
                                    next2.line,
                                    "error"
                            ));
                        }
                    } else {
                        warnings.add(new SkillRecord.ValidationIssue(
                                "dynamic_host_lookup",
                                "Dynamic host[...] lookup bypasses static method checking; prefer explicit host.<method>()",
                                tok.line,
                                "warning"
                        ));
                    }
                }
            }

            // 5. Warn on deprecated `slot_index` filter field usage in container_transfer calls
            if (tok.kind == TokenKind.IDENT && "slot_index".equals(tok.text)
                    && next != null && "=".equals(next.text)) {
                warnings.add(new SkillRecord.ValidationIssue(
                        "deprecated_slot_index",
                        "Prefer explicit from_slot / to_slot over legacy slot_index in container_transfer filters",
                        tok.line,
                        "warning"
                ));
            }

            // 6. Warn on `while true do` without visible break/return/host.sleep_ticks/host.abort in loop body
            if (tok.kind == TokenKind.IDENT && "while".equals(tok.text)
                    && next != null && next.kind == TokenKind.IDENT && "true".equals(next.text)
                    && next2 != null && next2.kind == TokenKind.IDENT && "do".equals(next2.text)) {
                if (!loopBodyHasExitOrYield(tokens, i + 3)) {
                    warnings.add(new SkillRecord.ValidationIssue(
                            "unbounded_while_true",
                            "while true loop has no obvious break, return, host.sleep_ticks, or host.abort; tick budgets will still cap it",
                            tok.line,
                            "warning"
                    ));
                }
            }
        }

        if (!hasEntryPoint) {
            errors.add(new SkillRecord.ValidationIssue(
                    "missing_entry_point",
                    "Skill must define a global entry point: function run(params)",
                    1,
                    "error"
            ));
        }
    }

    private static boolean loopBodyHasExitOrYield(List<Token> tokens, int bodyStart) {
        int depth = 1;
        for (int j = bodyStart; j < tokens.size() && depth > 0; j++) {
            Token t = tokens.get(j);
            if (t.kind == TokenKind.IDENT) {
                if ("do".equals(t.text) || "then".equals(t.text) || "function".equals(t.text) || "repeat".equals(t.text)) {
                    depth++;
                } else if ("end".equals(t.text) || "until".equals(t.text)) {
                    depth--;
                    if (depth == 0) {
                        break;
                    }
                } else if ("break".equals(t.text) || "return".equals(t.text)) {
                    return true;
                } else if ("host".equals(t.text)
                        && j + 2 < tokens.size()
                        && ".".equals(tokens.get(j + 1).text)
                        && ("sleep_ticks".equals(tokens.get(j + 2).text) || "abort".equals(tokens.get(j + 2).text))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int extractLineNumber(String errorMessage) {
        if (errorMessage == null) {
            return 1;
        }
        Matcher m = COMPILE_LINE_PATTERN.matcher(errorMessage);
        if (m.find()) {
            try {
                return Math.max(1, Integer.parseInt(m.group(1)));
            } catch (NumberFormatException ignored) {
            }
        }
        return 1;
    }

    private static int countLines(String source) {
        int lines = 1;
        for (int i = 0; i < source.length(); i++) {
            if (source.charAt(i) == '\n') {
                lines++;
            }
        }
        return lines;
    }

    // --- Minimal comment/string-aware Lua 5.2 tokenizer ---

    private enum TokenKind {
        IDENT,
        STRING,
        NUMBER,
        SYMBOL
    }

    private record Token(TokenKind kind, String text, int line) {
    }

    private static List<Token> tokenize(String src) {
        List<Token> tokens = new ArrayList<>();
        int n = src.length();
        int i = 0;
        int line = 1;

        while (i < n) {
            char c = src.charAt(i);

            if (c == '\n') {
                line++;
                i++;
                continue;
            }
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }

            // Comments: -- and --[=[ ... ]=]
            if (c == '-' && i + 1 < n && src.charAt(i + 1) == '-') {
                i += 2;
                int eq = matchLongBracketOpen(src, i);
                if (eq >= 0) {
                    i += eq + 2;
                    while (i < n) {
                        if (src.charAt(i) == '\n') {
                            line++;
                            i++;
                        } else if (matchLongBracketClose(src, i, eq)) {
                            i += eq + 2;
                            break;
                        } else {
                            i++;
                        }
                    }
                } else {
                    while (i < n && src.charAt(i) != '\n') {
                        i++;
                    }
                }
                continue;
            }

            // Long strings: [[ ... ]] or [=[ ... ]=]
            if (c == '[') {
                int eq = matchLongBracketOpen(src, i);
                if (eq >= 0) {
                    int startLine = line;
                    i += eq + 2;
                    StringBuilder sb = new StringBuilder();
                    while (i < n) {
                        if (matchLongBracketClose(src, i, eq)) {
                            i += eq + 2;
                            break;
                        }
                        char ch = src.charAt(i);
                        if (ch == '\n') {
                            line++;
                        }
                        sb.append(ch);
                        i++;
                    }
                    tokens.add(new Token(TokenKind.STRING, sb.toString(), startLine));
                    continue;
                }
            }

            // Short strings: '...' or "..."
            if (c == '\'' || c == '"') {
                char quote = c;
                int startLine = line;
                i++;
                StringBuilder sb = new StringBuilder();
                while (i < n) {
                    char ch = src.charAt(i);
                    if (ch == '\\' && i + 1 < n) {
                        char nextCh = src.charAt(i + 1);
                        if (nextCh == '\n') {
                            line++;
                        }
                        sb.append(nextCh);
                        i += 2;
                        continue;
                    }
                    if (ch == quote) {
                        i++;
                        break;
                    }
                    if (ch == '\n') {
                        line++;
                        i++;
                        break;
                    }
                    sb.append(ch);
                    i++;
                }
                tokens.add(new Token(TokenKind.STRING, sb.toString(), startLine));
                continue;
            }

            // Identifiers / keywords
            if (isIdentStart(c)) {
                int start = i;
                i++;
                while (i < n && isIdentPart(src.charAt(i))) {
                    i++;
                }
                tokens.add(new Token(TokenKind.IDENT, src.substring(start, i), line));
                continue;
            }

            // Numbers
            if (Character.isDigit(c)) {
                int start = i;
                i++;
                while (i < n && (Character.isLetterOrDigit(src.charAt(i)) || src.charAt(i) == '.')) {
                    i++;
                }
                tokens.add(new Token(TokenKind.NUMBER, src.substring(start, i), line));
                continue;
            }

            // Symbols
            tokens.add(new Token(TokenKind.SYMBOL, String.valueOf(c), line));
            i++;
        }

        return tokens;
    }

    private static int matchLongBracketOpen(String src, int pos) {
        int n = src.length();
        if (pos >= n || src.charAt(pos) != '[') {
            return -1;
        }
        int j = pos + 1;
        while (j < n && src.charAt(j) == '=') {
            j++;
        }
        if (j < n && src.charAt(j) == '[') {
            return j - pos - 1;
        }
        return -1;
    }

    private static boolean matchLongBracketClose(String src, int pos, int eqCount) {
        int n = src.length();
        if (pos + eqCount + 1 >= n || src.charAt(pos) != ']') {
            return false;
        }
        for (int k = 0; k < eqCount; k++) {
            if (src.charAt(pos + 1 + k) != '=') {
                return false;
            }
        }
        return src.charAt(pos + 1 + eqCount) == ']';
    }

    private static boolean isIdentStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return isIdentStart(c) || (c >= '0' && c <= '9');
    }
}
