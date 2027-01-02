package dev.aurelia.bridge;

/**
 * Canonical, concise operational instructions delivered to Muse at connector/session entry
 * ({@code GET /health}, {@code POST /session/join}, and OpenAPI {@code info.description}).
 */
public final class BridgeInstructions {

    public static final String SERVER_INSTRUCTIONS = """
            - Continuous listening: keep polling GET /events/wait (default 55s, up to 90s; timeout=0 for instant check).
            - Ack before acting: send a brief chat ack (POST /chat/send) or status (POST /status) before long or multi-step tool chains.
            - Check chat between cycles: run GET /events/wait?mode=chat&timeout=0&since_id=<last_chat_id> between long work cycles so player messages are never missed.
            - Lean brief: keep replies and context concise; avoid re-dumping full world state or history unnecessarily.
            - OpenAPI is truth: rely on GET /openapi.yaml for exact routes/schemas and refresh when schema_hash changes.
            - Follow hint on errors: read and follow the hint field on every HTTP error, ok: false response, Lua host.* error, and failure event before improvising.""";

    private BridgeInstructions() {
    }
}
